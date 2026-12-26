package app.traduttore.simultaneo

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/** Direzione della traduzione. */
enum class Direction(val from: Locale, val to: Locale) {
    EN_IT(Locale.US, Locale.ITALY),
    IT_EN(Locale.ITALY, Locale.US),
}

enum class Mode { DEVICE, LIVE }

/** Preferenze salvate sul telefono. */
class Prefs(context: Context) {
    val sp = context.applicationContext.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    var direction: Direction
        get() = Direction.valueOf(sp.getString("direction", null) ?: Direction.EN_IT.name)
        set(v) = sp.edit { putString("direction", v.name) }
    var mode: Mode
        get() = Mode.valueOf(sp.getString("mode", null) ?: Mode.DEVICE.name)
        set(v) = sp.edit { putString("mode", v.name) }
    var sync: Boolean
        get() = sp.getBoolean("sync", true)
        set(v) = sp.edit { putBoolean("sync", v) }
    var speaker: Boolean
        get() = sp.getBoolean("speaker", false)
        set(v) = sp.edit { putBoolean("speaker", v) }
    var useChatGpt: Boolean
        get() = sp.getBoolean("useChatGpt", true)
        set(v) = sp.edit { putBoolean("useChatGpt", v) }
    var speechModel: SpeechModel
        get() = SpeechModel.valueOf(sp.getString("speechModel", null) ?: SpeechModel.ACCURATE.name)
        set(v) = sp.edit { putString("speechModel", v.name) }
}

/** Una frase riconosciuta con la sua traduzione. */
data class Line(val original: String, val translated: String, val engine: String)

/** Stato condiviso tra il servizio che traduce e la schermata. */
object Live {
    val running = MutableStateFlow(false)
    val status = MutableStateFlow("Pronto.")
    val lines = MutableStateFlow<List<Line>>(emptyList())

    fun add(line: Line) = lines.update { (it + line).takeLast(60) }
}

private val HEADPHONES = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_USB_HEADSET,
)

fun AudioManager.headphonesConnected(): Boolean =
    getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONES }
