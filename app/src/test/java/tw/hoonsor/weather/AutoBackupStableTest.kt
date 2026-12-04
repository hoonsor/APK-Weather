package tw.hoonsor.weather

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import tw.hoonsor.weather.backup.Backup
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** 每日自動備份的輸出必須可重現（模組用 SHA-256 判斷「沒變就不另存」），而且「匯入」讀得懂 */
class AutoBackupStableTest {
    private fun settings() = JSONObject().put("refreshMinutes", 60).put("morningRain", true).put("widgetDefault", "A")

    private fun bytes(s: JSONObject) = ByteArrayOutputStream().also { Backup.writeStable(it, s) }.toByteArray()

    @Test fun sameSettingsSameBytes() {
        val a = bytes(settings())
        Thread.sleep(2100) // 跨過 zip 的 2 秒時間精度也要一樣：時間是固定的
        val b = bytes(settings())
        assertArrayEquals(a, b)
    }

    @Test fun differentSettingsDifferentBytes() {
        assertFalse(bytes(settings()).contentEquals(bytes(settings().put("refreshMinutes", 30))))
    }

    @Test fun zipHasBackupJsonWithoutExportTime() {
        val z = ZipInputStream(bytes(settings()).inputStream())
        val e = z.nextEntry!!
        assertEquals("backup.json", e.name)
        val o = JSONObject(z.readBytes().toString(Charsets.UTF_8))
        assertEquals("tw.hoonsor.weather", o.getString("app"))
        assertEquals(Backup.SCHEMA, o.getInt("schema"))
        assertFalse(o.has("exportedAt"))
        assertEquals(60, o.getJSONObject("settings").getInt("refreshMinutes"))
    }
}
