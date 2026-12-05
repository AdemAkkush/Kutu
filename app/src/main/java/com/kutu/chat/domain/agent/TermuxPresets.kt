package com.kutu.chat.domain.agent

/**
 * Termux için hazır geliştirme ortamları. Her biri köprüde arka plan süreci olarak çalışır (kurulum dakikalar sürebilir);
 * betik `##KUTU n/m Açıklama` satırlarıyla ilerlemeyi bildirir, uygulama bunları okuyup ilerleme çubuğu gösterir.
 */
data class TermuxPreset(
    val id: String,
    val title: String,
    val description: String,
    /** Kurulu sayılması için köprünün /health yanıtında bulunması gereken araçlar. */
    val tools: List<String>,
    val script: String,
) {
    fun isInstalled(found: Set<String>): Boolean = tools.all { it in found }
    fun missing(found: Set<String>): List<String> = tools.filter { it !in found }
}

data class TermuxPresetProgress(val step: Int, val total: Int, val label: String, val done: Boolean)

object TermuxPresets {
    const val STEP_MARK = "##KUTU "
    const val DONE_MARK = "##KUTU-TAMAM"

    private const val PREFIX = "/data/data/com.termux/files/usr"
    private const val HOME = "/data/data/com.termux/files/home"

    // Termux sürekli güncellenen bir dağıtımdır; yeni paket kurmadan önce yükseltme yapılmazsa kütüphane uyumsuzlukları çıkar.
    // Tek satır olmalı: çok satırlı ekleme, içine konduğu betiğin trimIndent hesabını bozar.
    private const val UPGRADE = "export DEBIAN_FRONTEND=noninteractive; yes | pkg upgrade -y -o Dpkg::Options::=--force-confnew"

    val ANDROID = TermuxPreset(
        id = "android",
        title = "Android geliştirme",
        description = "JDK 17, Gradle, aapt2 ve Android SDK (platform 35, build-tools 35). Telefonda APK derlemek için.",
        tools = listOf("java", "gradle", "aapt2", "sdkmanager"),
        script = """
            set -e
            echo "##KUTU 1/5 Paketler güncelleniyor"
            $UPGRADE
            echo "##KUTU 2/5 JDK 17, Gradle ve aapt2 kuruluyor"
            pkg install -y -o Dpkg::Options::=--force-confnew openjdk-17 gradle aapt2 wget unzip git
            echo "##KUTU 3/5 Android komut satırı araçları indiriliyor"
            mkdir -p $HOME/android-sdk/cmdline-tools
            if [ ! -x $HOME/android-sdk/cmdline-tools/latest/bin/sdkmanager ]; then
              cd $HOME/android-sdk/cmdline-tools
              wget -q https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip -O tools.zip
              unzip -qo tools.zip && rm -rf latest tools.zip && mv cmdline-tools latest
            fi
            echo "##KUTU 4/5 SDK platformu ve build-tools kuruluyor (birkaç dakika sürebilir)"
            yes | $HOME/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$HOME/android-sdk --licenses > /dev/null
            $HOME/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$HOME/android-sdk "platforms;android-35" "build-tools;35.0.0"
            echo "##KUTU 5/5 Gradle ayarları yapılıyor"
            mkdir -p $HOME/.gradle
            grep -q aapt2FromMavenOverride $HOME/.gradle/gradle.properties 2>/dev/null || echo "android.aapt2FromMavenOverride=$PREFIX/bin/aapt2" >> $HOME/.gradle/gradle.properties
            grep -q ANDROID_HOME $HOME/.bashrc 2>/dev/null || echo "export ANDROID_HOME=$HOME/android-sdk" >> $HOME/.bashrc
            echo "$DONE_MARK"
        """.trimIndent(),
    )

    val NODE = TermuxPreset(
        id = "node",
        title = "Node.js",
        description = "Node.js LTS, npm ve git. Web uygulamaları, Vite/React projeleri ve betikler için.",
        tools = listOf("node", "npm", "git"),
        script = """
            set -e
            echo "##KUTU 1/2 Paketler güncelleniyor"
            $UPGRADE
            echo "##KUTU 2/2 Node.js LTS ve git kuruluyor"
            pkg install -y -o Dpkg::Options::=--force-confnew nodejs-lts git
            node --version && npm --version
            echo "$DONE_MARK"
        """.trimIndent(),
    )

    val PYTHON = TermuxPreset(
        id = "python",
        title = "Python",
        description = "Python 3, pip ve git. Betikler, veri işleme ve küçük sunucular için.",
        tools = listOf("python", "pip", "git"),
        script = """
            set -e
            echo "##KUTU 1/2 Paketler güncelleniyor"
            $UPGRADE
            echo "##KUTU 2/2 Python ve git kuruluyor"
            pkg install -y -o Dpkg::Options::=--force-confnew python git
            python --version && pip --version
            echo "$DONE_MARK"
        """.trimIndent(),
    )

    val BASICS = TermuxPreset(
        id = "basics",
        title = "Temel araçlar",
        description = "git, curl, wget, zip/unzip, ripgrep, openssh ve C/C++ derleyicisi (clang, cmake).",
        tools = listOf("git", "clang", "cmake"),
        script = """
            set -e
            echo "##KUTU 1/2 Paketler güncelleniyor"
            $UPGRADE
            echo "##KUTU 2/2 Temel araçlar kuruluyor"
            pkg install -y -o Dpkg::Options::=--force-confnew git curl wget zip unzip ripgrep openssh clang cmake make
            echo "$DONE_MARK"
        """.trimIndent(),
    )

    val ALL = listOf(ANDROID, NODE, PYTHON, BASICS)

    fun processId(preset: TermuxPreset) = "kurulum-${preset.id}"

    /** Kurulum günlüğündeki son `##KUTU n/m` satırından ilerlemeyi çıkarır. */
    fun progress(logs: String): TermuxPresetProgress? {
        val done = logs.contains(DONE_MARK)
        val last = logs.lineSequence().map { it.trim() }.lastOrNull { it.startsWith(STEP_MARK) } ?: return if (done) TermuxPresetProgress(1, 1, "Tamamlandı", true) else null
        val m = Regex("""^##KUTU (\d+)/(\d+)\s*(.*)$""").find(last) ?: return null
        val (step, total, label) = m.destructured
        return TermuxPresetProgress(step.toInt(), total.toInt(), if (done) "Tamamlandı" else label, done)
    }
}
