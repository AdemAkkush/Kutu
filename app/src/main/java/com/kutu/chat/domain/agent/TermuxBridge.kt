package com.kutu.chat.domain.agent

import com.kutu.chat.data.api.NvidiaApi
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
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
 * Android'in targetSdk=35 SELinux/W^X kısıtını aşarak telefonda yerel JDK 17, Gradle, Python, Node,
 * Git ve Android SDK araçlarını çalıştırmayı sağlar.
 */
class TermuxBridge(
    private val client: OkHttpClient = defaultClient(),
) {
    suspend fun health(baseUrl: String, token: String): TermuxHealth = withContext(Dispatchers.IO) {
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
            NvidiaApi.JSON.decodeFromString<TermuxHealth>(body)
        }
    }

    suspend fun exec(
        baseUrl: String,
        token: String,
        command: String,
        cwd: String = "",
        timeoutSec: Int = 120,
    ): TermuxExecResponse = withContext(Dispatchers.IO) {
        ShellRunner.checkDangerous(command)?.let {
            return@withContext TermuxExecResponse(exitCode = -1, stderr = it)
        }
        val safeTimeout = timeoutSec.coerceIn(5, 300)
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
            .readTimeout((safeTimeout + 15).toLong(), TimeUnit.SECONDS)
            .build()
        callClient.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                throw IOException("Termux köprüsü hatası (${res.code}): ${body.take(300)}")
            }
            NvidiaApi.JSON.decodeFromString<TermuxExecResponse>(body)
        }
    }

    companion object {
        const val DEFAULT_URL = "http://127.0.0.1:8765"
        private val JSON_MEDIA = "application/json".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(135, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        /** Termux'ta tek yapıştırmayla yerel Kutu köprüsünü (127.0.0.1) kurup başlatan kurulum komutu. */
        fun bridgeSetupCommand(token: String, port: Int = 8765): String = """
pkg update -y && pkg install -y python && cat <<'PYEOF' > ~/kutu-bridge.py
import json, os, shutil, subprocess, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TOKEN = "$token"
PORT = $port

def detect_tools():
    found = {}
    for name in ["java", "javac", "gradle", "python", "node", "npm", "git", "aapt2", "sdkmanager", "clang", "rustc"]:
        p = shutil.which(name)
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
        timeout = min(max(int(req.get("timeoutSec", 120)), 5), 300)
        t0 = time.time()
        try:
            p = subprocess.run(cmd, shell=True, cwd=cwd, capture_output=True, text=True, timeout=timeout)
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

print(f"Kutu Termux Bridge calisiyor: http://127.0.0.1:{PORT}")
ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
PYEOF
python ~/kutu-bridge.py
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
