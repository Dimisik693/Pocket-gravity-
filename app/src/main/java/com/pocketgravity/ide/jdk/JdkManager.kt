package com.pocketgravity.ide.jdk

import android.net.Uri
import com.pocketgravity.ide.files.SafFileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class JdkManager(private val fileManager: SafFileManager) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val supportedVersions: List<Int> = (8..25).toList()

    fun getAdoptiumUrl(version: Int): String {
        return "https://api.adoptium.net/v3/binary/latest/$version/ga/linux/aarch64/jdk/hotspot/normal/eclipse"
    }

    fun getTermuxCommand(version: Int): String {
        return when (version) {
            17 -> "pkg update && pkg install -y openjdk-17"
            21 -> "pkg update && pkg install -y openjdk-21"
            else -> {
                val url = getAdoptiumUrl(version)
                "mkdir -p ~/jdk-$version && curl -L \"$url\" -o ~/jdk-$version.tar.gz && tar -xzf ~/jdk-$version.tar.gz -C ~/jdk-$version --strip-components=1 && export JAVA_HOME=~/jdk-$version && export PATH=\$JAVA_HOME/bin:\$PATH && java -version"
            }
        }
    }

    suspend fun downloadJdkArchiveToFolder(
        folderUri: Uri,
        version: Int,
        onStatus: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            onStatus("Подключение к Eclipse Adoptium (JDK $version ARM64)...")
            val req = Request.Builder().url(getAdoptiumUrl(version)).get().build()
            val resp = client.newCall(req).execute()
            if (!resp.isSuccessful) {
                error("Сборка Adoptium для JDK $version ARM64 недоступна (HTTP ${resp.code}). Попробуйте LTS-версию (8, 11, 17, 21, 25).")
            }
            val bytes = resp.body?.bytes() ?: error("Пустой ответ сервера")
            onStatus("Сохранение архива (${bytes.size / (1024 * 1024)} МБ)...")
            val savedPath = fileManager.writeBinaryFile(
                folderUri,
                ".pocketgravity/jdk/jdk-$version-linux-aarch64.tar.gz",
                bytes
            ).getOrThrow()
            "JDK $version сохранён в $savedPath"
        }
    }
}
