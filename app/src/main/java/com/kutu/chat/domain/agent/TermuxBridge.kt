package com.kutu.chat.domain.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.kutu.chat.data.api.NvidiaApi
import java.io.IOException
import java.net.ConnectException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class TermuxHealth(
    val ok: Boolean = true,
    val tools: Map<String, String> = emptyMap(),
    val home: String = "",
)

@Serializable
data class TermuxExecResponse(
    val exitCode: Int = -1,
    val stdout: String = "",
    val stderr: String = "",
    val timedOut: Boolean = false,
    val durationMs: Long = 0L,
)

/**
 * Telefondaki Termux ortamında çalışan yerel köprü (127.0.0.1:8765) ile iletişim kurar.
 * Köprü kapalıysa [autoStarter] üzerinden Termux'un resmi RUN_COMMAND servisiyle köprüyü
 * arka planda otomatik uyandırıp komutu kesintisiz çalıştırır.
 */
class TermuxBridge(
    private val client: OkHttpClient = defaultClient(),
    private val autoStarter: (suspend () -> Boolean)? = null,
    private val wakePollDelayMs: Long = 500L,
    private val wakeMaxAttempts: Int = 20,
) {
    suspend fun health(
        baseUrl: String,
        token: String,
        autoWake: Boolean = false,
    ): TermuxHealth = withContext(Dispatchers.IO) {
        try {
            healthOnce(baseUrl, token)
        } catch (e: IOException) {
            if (!autoWake || !isConnectFailure(e) || autoStarter == null) throw e
            wakeAndWait(baseUrl, token)
        }
    }

    suspend fun exec(
        baseUrl: String,
        token: String,
        command: String,
        cwd: String = "",
        timeoutSec: Int = 180,
        autoWake: Boolean = true,
    ): TermuxExecResponse = withContext(Dispatchers.IO) {
        ShellRunner.checkDangerous(command)?.let {
            return@withContext TermuxExecResponse(exitCode = -1, stderr = it)
        }
        try {
            execOnce(baseUrl, token, command, cwd, timeoutSec)
        } catch (e: IOException) {
            if (!autoWake || !isConnectFailure(e) || autoStarter == null) throw e
            wakeAndWait(baseUrl, token)
            execOnce(baseUrl, token, command, cwd, timeoutSec)
        }
    }

    private fun healthOnce(baseUrl: String, token: String): TermuxHealth {
        val url = baseUrl.trim().trimEnd('/') + "/health"
        val req = Request.Builder()
            .url(url)
            .header("X-Kutu-Token", token.trim())
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException(
                    when (res.code) {
                        401, 403 -> "Termux köprüsü yetkilendirme hatası (${res.code}): token eşleşmiyor."
                        else -> "Termux köprüsü yanıt vermedi (${res.code}): $body"
                    },
                )
            }
            return NvidiaApi.JSON.decodeFromString<TermuxHealth>(body)
        }
    }

    private fun execOnce(
        baseUrl: String,
        token: String,
        command: String,
        cwd: String,
        timeoutSec: Int,
    ): TermuxExecResponse {
        val safeTimeout = timeoutSec.coerceIn(5, 600)
        val payload = buildJsonObject {
            put("command", command)
            if (cwd.isNotBlank()) put("cwd", cwd)
            put("timeoutSec", safeTimeout)
        }.toString()
        val url = baseUrl.trim().trimEnd('/') + "/exec"
        val req = Request.Builder()
            .url(url)
            .header("X-Kutu-Token", token.trim())
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
        val callClient = client.newBuilder()
            .readTimeout((safeTimeout + 20).toLong(), TimeUnit.SECONDS)
            .build()
        callClient.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException("Termux köprüsü hatası (${res.code}): ${body.take(300)}")
            }
            return NvidiaApi.JSON.decodeFromString<TermuxExecResponse>(body)
        }
    }

    private suspend fun wakeAndWait(baseUrl: String, token: String): TermuxHealth {
        val started = runCatching { autoStarter?.invoke() == true }.getOrDefault(false)
        if (!started) {
            throw IOException(
                "Termux köprüsü çalışmıyor ve otomatik başlatılamadı. " +
                    "Ayarlar → Termux kartından 'Otomatik başlatma izni ver' seçeneğini onaylayın veya Termux'ta 'sh ~/start-kutu-bridge.sh' çalıştırın.",
            )
        }
        var lastErr: IOException? = null
        repeat(wakeMaxAttempts.coerceAtLeast(1)) {
            delay(wakePollDelayMs)
            try {
                return healthOnce(baseUrl, token)
            } catch (e: IOException) {
                lastErr = e
                // 401/403 yetkilendirme hatasıysa boşuna beklemeye gerek yok
                if (e.message.orEmpty().contains("401") || e.message.orEmpty().contains("403")) throw e
            }
        }
        throw IOException(
            "Termux otomatik uyandırıldı ancak köprü yanıt vermedi. " +
                "Termux'ta 1. kurulum adımını çalıştırdığınızdan (allow-external-apps=true) emin olun. " +
                "Son hata: ${lastErr?.message.orEmpty()}",
        )
    }

    private fun isConnectFailure(e: IOException): Boolean {
        if (e is ConnectException) return true
        val msg = e.message.orEmpty().lowercase()
        return "failed to connect" in msg || "connection refused" in msg || "econnrefused" in msg
    }

    companion object {
        const val DEFAULT_URL = "http://127.0.0.1:8765"
        const val TERMUX_PACKAGE = "com.termux"
        const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
        private const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
        private const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        private const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        private const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        private const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
        private const val TERMUX_HOME = "/data/data/com.termux/files/home"
        private const val START_SCRIPT_PATH = "$TERMUX_HOME/start-kutu-bridge.sh"

        private val JSON_MEDIA = "application/json".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(200, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        fun isTermuxInstalled(context: Context): Boolean = runCatching {
            context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE) != null
        }.getOrDefault(false)

        fun hasRunCommandPermission(context: Context): Boolean = runCatching {
            ContextCompat.checkSelfPermission(context, PERMISSION_RUN_COMMAND) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        /**
         * Termux'un resmi RunCommandService mekanizmasıyla `~/start-kutu-bridge.sh` betiğini
         * arka planda çalıştırarak köprüyü isteğe bağlı otomatik uyandırır.
         */
        fun androidAutoStarter(context: Context): suspend () -> Boolean = {
            if (!isTermuxInstalled(context) || !hasRunCommandPermission(context)) {
                false
            } else {
                val intent = Intent(ACTION_RUN_COMMAND).apply {
                    setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
                    putExtra(EXTRA_COMMAND_PATH, START_SCRIPT_PATH)
                    putExtra(EXTRA_WORKDIR, TERMUX_HOME)
                    putExtra(EXTRA_BACKGROUND, true)
                    putExtra(EXTRA_SESSION_ACTION, "0")
                }
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                    true
                }.getOrElse {
                    runCatching {
                        context.startService(intent)
                        true
                    }.getOrDefault(false)
                }
            }
        }

        /**
         * Termux'ta tek yapıştırmayla:
         * 1) `allow-external-apps = true` ayarını açar (Kutu'nun otomatik uyandırabilmesi için),
         * 2) `~/kutu-bridge.py` köprüsünü kurar (paket kurulumu ve SDK ortam değişkenleriyle),
         * 3) `~/start-kutu-bridge.sh` ve `~/.termux/boot/kutu-bridge.sh` otomatik başlatma betiklerini yazar,
         * 4) Köprüyü arka planda hemen başlatır.
         */
        fun bridgeSetupCommand(token: String, port: Int = 8765): String = """
pkg update -y && pkg install -y python && \
mkdir -p ~/.termux ~/.termux/boot && \
(grep -q '^allow-external-apps' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties) && \
(command -v termux-reload-settings >/dev/null 2>&1 && termux-reload-settings || true) && \
cat <<'PYEOF' > ~/kutu-bridge.py
import json, os, shutil, subprocess, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TOKEN = "$token"
PORT = $port

def build_env():
    env = os.environ.copy()
    home = os.path.expanduser("~")
    prefix_bin = "/data/data/com.termux/files/usr/bin"
    sdk = os.path.join(home, "android-sdk")
    extra = [prefix_bin]
    if os.path.isdir(sdk):
        env["ANDROID_HOME"] = sdk
        env["ANDROID_SDK_ROOT"] = sdk
        extra.extend([
            os.path.join(sdk, "cmdline-tools", "latest", "bin"),
            os.path.join(sdk, "platform-tools"),
        ])
    cur_path = env.get("PATH", "")
    env["PATH"] = ":".join([p for p in extra if p not in cur_path.split(":")] + [cur_path]).strip(":")
    env["HOME"] = home
    env["DEBIAN_FRONTEND"] = "noninteractive"
    return env

def detect_tools():
    env_path = build_env().get("PATH", "")
    found = {}
    for name in ["pkg", "java", "javac", "gradle", "python", "pip", "node", "npm", "git", "aapt2", "sdkmanager", "clang", "cmake", "go", "rustc"]:
        p = shutil.which(name, path=env_path)
        if p:
            found[name] = p
    return found

class Handler(BaseHTTPRequestHandler):
    def _auth(self):
        if self.headers.get("X-Kutu-Token", "") != TOKEN:
            self.send_response(401)
            self.end_headers()
            self.wfile.write(b'{"error":"unauthorized"}')
            return False
        return True

    def _json(self, code, data):
        raw = json.dumps(data).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        if not self._auth(): return
        if self.path == "/health":
            self._json(200, {"ok": True, "tools": detect_tools(), "home": os.path.expanduser("~")})
        else:
            self._json(404, {"error": "not found"})

    def do_POST(self):
        if not self._auth(): return
        if self.path != "/exec":
            self._json(404, {"error": "not found"}); return
        n = int(self.headers.get("Content-Length", "0"))
        req = json.loads(self.rfile.read(n).decode("utf-8"))
        cmd = req.get("command", "")
        cwd = req.get("cwd", "") or os.path.expanduser("~")
        if not os.path.isdir(cwd): cwd = os.path.expanduser("~")
        timeout = min(max(int(req.get("timeoutSec", 180)), 5), 600)
        t0 = time.time()
        try:
            p = subprocess.run(cmd, shell=True, cwd=cwd, env=build_env(), capture_output=True, text=True, timeout=timeout)
            self._json(200, {
                "exitCode": p.returncode,
                "stdout": p.stdout[-16000:],
                "stderr": p.stderr[-8000:],
                "timedOut": False,
                "durationMs": int((time.time() - t0) * 1000),
            })
        except subprocess.TimeoutExpired as e:
            self._json(200, {
                "exitCode": -1,
                "stdout": (e.stdout or "")[-16000:] if isinstance(e.stdout, str) else "",
                "stderr": "Zaman asimi (" + str(timeout) + "s)",
                "timedOut": True,
                "durationMs": int((time.time() - t0) * 1000),
            })

    def log_message(self, fmt, *args): pass

print(f"Kutu Termux Bridge calisiyor: http://127.0.0.1:{PORT}", flush=True)
ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
PYEOF
cat <<'SHEOF' > ~/start-kutu-bridge.sh
#!/data/data/com.termux/files/usr/bin/sh
export PATH="/data/data/com.termux/files/usr/bin:${'$'}PATH"
if python -c "import socket; s=socket.socket(); s.settimeout(0.5); s.connect(('127.0.0.1', $port)); s.close()" 2>/dev/null; then
  exit 0
fi
command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock >/dev/null 2>&1 || true
nohup python /data/data/com.termux/files/home/kutu-bridge.py > /data/data/com.termux/files/home/kutu-bridge.log 2>&1 &
sleep 1
SHEOF
chmod +x ~/start-kutu-bridge.sh && \
cp ~/start-kutu-bridge.sh ~/.termux/boot/kutu-bridge.sh && \
chmod +x ~/.termux/boot/kutu-bridge.sh && \
~/start-kutu-bridge.sh && \
echo "Kutu Termux Koprusu arka planda baslatildi ve otomatik uyandirma hazir!"
        """.trimIndent()

        /** Termux'ta JDK 17 + Gradle + Python + Node + Git + C/C++ kurulum komutu. */
        val toolchainInstallCommand: String =
            "pkg update -y && pkg install -y openjdk-17 gradle python nodejs git clang aapt2 && termux-setup-storage"

        /** Termux'ta ARM64 uyumlu Android SDK (cmdline-tools + platform 35 + aapt2 ayarı) kurulum komutu. */
        val androidSdkInstallCommand: String = """
pkg install -y openjdk-17 wget unzip aapt2 && \
mkdir -p ~/android-sdk/cmdline-tools && cd ~/android-sdk/cmdline-tools && \
wget -q https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip -O tools.zip && \
unzip -qo tools.zip && rm -rf latest tools.zip && mv cmdline-tools latest && \
export ANDROID_HOME=~/android-sdk && export PATH="${'$'}PATH:${'$'}ANDROID_HOME/cmdline-tools/latest/bin" && \
yes | sdkmanager --licenses && sdkmanager "platforms;android-35" "build-tools;35.0.0" && \
grep -q ANDROID_HOME ~/.bashrc || printf '\nexport ANDROID_HOME=~/android-sdk\nexport PATH="${'$'}PATH:${'$'}ANDROID_HOME/cmdline-tools/latest/bin"\n' >> ~/.bashrc && \
echo "Android SDK hazir! Gradle icin -Pandroid.aapt2FromMavenOverride=$(which aapt2) kullanin."
        """.trimIndent()
    }
}
