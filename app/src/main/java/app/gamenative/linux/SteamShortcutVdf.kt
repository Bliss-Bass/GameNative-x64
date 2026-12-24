package app.gamenative.linux

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * Binary Steam shortcuts.vdf, the file Heroic edits when it adds a non-Steam game.
 */
internal object SteamShortcutVdf {
    data class Shortcut(
        val appName: String,
        val exe: String,
        val startDir: String,
        val launchOptions: String,
        val appId: Int,
        val tags: List<String> = listOf(TAG),
    )

    const val TAG = "GameNative"
    const val LAUNCH_PREFIX = "gamenative://"

    fun shortcutAppId(exe: String, appName: String): Int {
        val crc = CRC32()
        crc.update((exe + appName).toByteArray(Charsets.UTF_8))
        return (crc.value.toInt() or 0x80000000.toInt())
    }

    fun write(shortcuts: List<Shortcut>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x00)
        writeString(out, "shortcuts")
        shortcuts.forEachIndexed { index, shortcut ->
            out.write(0x00)
            writeString(out, index.toString())
            writeStringField(out, "AppName", shortcut.appName)
            writeStringField(out, "Exe", shortcut.exe)
            writeStringField(out, "StartDir", shortcut.startDir)
            writeStringField(out, "icon", "")
            writeStringField(out, "ShortcutPath", "")
            writeStringField(out, "LaunchOptions", shortcut.launchOptions)
            writeIntField(out, "IsHidden", 0)
            writeIntField(out, "AllowDesktopConfig", 1)
            writeIntField(out, "AllowOverlay", 1)
            writeIntField(out, "OpenVR", 0)
            writeIntField(out, "Devkit", 0)
            writeStringField(out, "DevkitGameID", "")
            writeIntField(out, "DevkitOverrideAppID", 0)
            writeIntField(out, "LastPlayTime", 0)
            writeIntField(out, "appid", shortcut.appId)
            out.write(0x00)
            writeString(out, "tags")
            shortcut.tags.forEachIndexed { tagIndex, tag ->
                writeStringField(out, tagIndex.toString(), tag)
            }
            out.write(0x08)
            out.write(0x08)
        }
        out.write(0x08)
        out.write(0x08)
        return out.toByteArray()
    }

    fun read(bytes: ByteArray): List<Shortcut> {
        if (bytes.isEmpty()) return emptyList()
        val cursor = Cursor(bytes)
        if (cursor.u8() != 0x00) return emptyList()
        if (cursor.string() != "shortcuts") return emptyList()
        val shortcuts = mutableListOf<Shortcut>()
        while (cursor.hasRemaining()) {
            val type = cursor.u8()
            if (type == 0x08) break
            if (type != 0x00) return shortcuts
            cursor.string() // index
            var appName = ""
            var exe = ""
            var startDir = ""
            var launchOptions = ""
            var appId = 0
            val tags = mutableListOf<String>()
            while (cursor.hasRemaining()) {
                when (val fieldType = cursor.u8()) {
                    0x08 -> break
                    0x01 -> {
                        val key = cursor.string()
                        val value = cursor.string()
                        when (key) {
                            "AppName", "appname" -> appName = value
                            "Exe", "exe" -> exe = value
                            "StartDir", "startdir" -> startDir = value
                            "LaunchOptions", "launchoptions" -> launchOptions = value
                        }
                    }
                    0x02 -> {
                        val key = cursor.string()
                        val value = cursor.int32()
                        if (key == "appid") appId = value
                    }
                    0x00 -> {
                        val key = cursor.string()
                        if (key == "tags") {
                            while (cursor.hasRemaining()) {
                                when (val tagType = cursor.u8()) {
                                    0x08 -> break
                                    0x01 -> {
                                        cursor.string()
                                        tags += cursor.string()
                                    }
                                    else -> return shortcuts
                                }
                            }
                        } else {
                            skipMap(cursor)
                        }
                    }
                    else -> return shortcuts
                }
            }
            if (appName.isNotEmpty() || exe.isNotEmpty()) {
                shortcuts += Shortcut(appName, exe, startDir, launchOptions, appId, tags)
            }
        }
        return shortcuts
    }

    fun merge(existing: List<Shortcut>, gamenative: List<Shortcut>): List<Shortcut> {
        val kept = existing.filterNot { shortcut ->
            shortcut.tags.any { it.equals(TAG, ignoreCase = true) } ||
                shortcut.launchOptions.startsWith(LAUNCH_PREFIX)
        }
        return kept + gamenative
    }

    private fun writeStringField(out: ByteArrayOutputStream, key: String, value: String) {
        out.write(0x01)
        writeString(out, key)
        writeString(out, value)
    }

    private fun writeIntField(out: ByteArrayOutputStream, key: String, value: Int) {
        out.write(0x02)
        writeString(out, key)
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value)
        out.write(buf.array())
    }

    private fun writeString(out: ByteArrayOutputStream, value: String) {
        out.write(value.toByteArray(Charsets.UTF_8))
        out.write(0x00)
    }

    private fun skipMap(cursor: Cursor) {
        while (cursor.hasRemaining()) {
            when (cursor.u8()) {
                0x08 -> return
                0x00 -> {
                    cursor.string()
                    skipMap(cursor)
                }
                0x01 -> {
                    cursor.string()
                    cursor.string()
                }
                0x02 -> {
                    cursor.string()
                    cursor.int32()
                }
                else -> return
            }
        }
    }

    private class Cursor(private val bytes: ByteArray) {
        private var index = 0
        fun hasRemaining(): Boolean = index < bytes.size
        fun u8(): Int = bytes[index++].toInt() and 0xff
        fun string(): String {
            val start = index
            while (index < bytes.size && bytes[index] != 0.toByte()) index++
            val value = bytes.copyOfRange(start, index).toString(Charsets.UTF_8)
            if (index < bytes.size) index++
            return value
        }
        fun int32(): Int {
            val value = ByteBuffer.wrap(bytes, index, 4).order(ByteOrder.LITTLE_ENDIAN).int
            index += 4
            return value
        }
    }
}
