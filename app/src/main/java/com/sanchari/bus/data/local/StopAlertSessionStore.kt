package com.sanchari.bus.data.local

import android.content.Context
import android.util.AtomicFile
import com.sanchari.bus.data.model.StopAlertConfig
import com.sanchari.bus.data.model.StopAlertPhase
import com.sanchari.bus.data.model.StopAlertStatus
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

/** Call on IO. Only the last destination/outcome is retained, never device fixes. */
class StopAlertSessionStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "stop_alert_session.json"))

    fun read(): StopAlertStatus? = synchronized(lock) {
        val text = try {
            file.openRead().bufferedReader().use { it.readText() }
        } catch (e: FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return@synchronized null
        }
        try {
            val json = JSONObject(text)
            require(json.getInt("version") == 1)
            val config = StopAlertConfig(
                json.getString("sessionId"), json.getString("destinationName"),
                json.getDouble("latitude"), json.getDouble("longitude"),
                json.getDouble("radiusMeters"),
                if (json.isNull("stopId")) null else json.getInt("stopId")
            )
            StopAlertStatus(config, StopAlertPhase.valueOf(json.getString("phase")))
        } catch (e: JSONException) {
            throw IOException("Invalid stop alert session", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Invalid stop alert session", e)
        }
    }

    fun write(status: StopAlertStatus): Unit = synchronized(lock) {
        val config = status.config
        val bytes = JSONObject().apply {
            put("version", 1)
            put("sessionId", config.sessionId)
            put("destinationName", config.destinationName)
            put("latitude", config.latitude)
            put("longitude", config.longitude)
            put("radiusMeters", config.radiusMeters)
            put("stopId", config.stopId ?: JSONObject.NULL)
            put("phase", status.phase.name)
        }.toString().toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (e: IOException) {
            file.failWrite(stream)
            throw e
        }

    }

    companion object {
        private val lock = Any()
    }
}
