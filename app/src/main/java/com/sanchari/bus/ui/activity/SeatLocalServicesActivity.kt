package com.sanchari.bus.ui.activity

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyImporter
import com.sanchari.bus.data.local.SeatJourneyStore
import com.sanchari.bus.data.manager.SeatBookingData
import com.sanchari.bus.data.manager.SeatImport
import com.sanchari.bus.data.manager.SeatLocalServices
import com.sanchari.bus.data.model.SeatLocalService
import com.sanchari.bus.databinding.ActivitySeatLibraryBinding
import com.sanchari.bus.databinding.ItemSeatLibraryBinding
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Local services saved for Seat Management, with JSON export and import. With
 * [EXTRA_PICK] it returns the chosen service and shows whether it fits the bookings.
 */
class SeatLocalServicesActivity : SeatBaseActivity() {
    companion object {
        private const val STATE_EXPORT = "export_service"
    }

    private lateinit var binding: ActivitySeatLibraryBinding
    private var pick = false
    private var exportId: String? = null

    private val editor = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val id = result.data?.getStringExtra(EXTRA_LOCAL_SERVICE_ID)
        if (pick && result.resultCode == RESULT_OK && id != null) choose(id)
    }

    private val exporter = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val id = exportId
        exportId = null
        if (uri != null && id != null) export(id, uri)
    }

    private val importer = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) import(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        pick = intent.getBooleanExtra(EXTRA_PICK, false)
        exportId = savedInstanceState?.getString(STATE_EXPORT)
        binding.toolbar.setTitle(if (pick) R.string.seat_local_services_choose_title else R.string.seat_local_services_title)
        binding.libraryIntro.setText(if (pick) R.string.seat_local_services_pick_intro else R.string.seat_local_services_intro)
        binding.libraryNew.setText(R.string.seat_local_service_new)
        binding.libraryNew.setOnClickListener { openEditor(null) }
        binding.libraryImport.visibility = View.VISIBLE
        binding.libraryImport.setText(R.string.seat_local_service_import)
        binding.libraryImport.setOnClickListener {
            if (ready()) importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        binding.secondHeading.setText(R.string.seat_local_services_saved)
        binding.emptyList.setText(R.string.seat_local_services_empty)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_EXPORT, exportId)
    }

    override fun onStart() {
        super.onStart()
        refresh()
    }

    private fun refresh() {
        if (busy || isFinishing) return
        val staged = intent.getStringExtra(EXTRA_STAGED_PATH)
        runOperation({
            val services = SeatJourneyStore(applicationContext).use { it.listLocalServices() }
            val data = if (pick && staged != null) SeatJourneyImporter.load(applicationContext, staged) else null
            services to data
        }) { (services, data) -> render(services, data) }
    }

    private fun render(services: List<SeatLocalService>, data: SeatBookingData?) {
        binding.secondList.removeAllViews()
        binding.emptyList.visibility = if (services.isEmpty()) View.VISIBLE else View.GONE
        val ranked = if (data == null) services else services.sortedByDescending { fits(data, it) }
        ranked.forEach { service ->
            val item = ItemSeatLibraryBinding.inflate(layoutInflater, binding.secondList, true)
            item.itemTitle.text = service.name
            item.itemSubtitle.text = listOf(
                service.busType,
                getString(R.string.seat_route_summary, service.stops.first().name, service.stops.last().name, service.stops.size)
            ).filter { it.isNotBlank() }.joinToString(" · ")
            val status = data?.let { if (fits(data, service)) R.string.seat_service_fits else R.string.seat_service_needs_mapping }
            item.itemStatus.visibility = if (status == null) View.GONE else View.VISIBLE
            status?.let {
                item.itemStatus.setText(it)
                item.itemStatus.setTextColor(getColor(if (it == R.string.seat_service_fits) R.color.action_green else R.color.service_not_running))
            }
            item.itemActions.visibility = View.VISIBLE
            item.itemEdit.contentDescription = getString(R.string.seat_edit_named, service.name)
            item.itemEdit.setOnClickListener { openEditor(service.id) }
            item.itemExport.contentDescription = getString(R.string.seat_export_named, service.name)
            item.itemExport.setOnClickListener {
                if (ready()) {
                    exportId = service.id
                    exporter.launch(SeatLocalServices.fileName(service))
                }
            }
            item.itemDelete.contentDescription = getString(R.string.seat_delete_named, service.name)
            item.itemDelete.setOnClickListener {
                confirm(getString(R.string.seat_local_service_delete), getString(R.string.seat_local_service_delete_confirm)) {
                    runOperation({ SeatJourneyStore(applicationContext).use { it.deleteLocalService(service.id) } }) { refresh() }
                }
            }
            item.root.contentDescription = listOfNotNull(
                service.name, item.itemSubtitle.text, status?.let(::getString)
            ).joinToString(". ")
            item.root.setOnClickListener {
                if (!ready()) return@setOnClickListener
                if (pick) choose(service.id) else openEditor(service.id)
            }
        }
    }

    private fun fits(data: SeatBookingData, service: SeatLocalService): Boolean = try {
        val visits = SeatImport.localVisits(service)
        val mapping = SeatImport.autoStopMapping(data, visits)
        SeatImport.unmappedStops(data, mapping).isEmpty() && SeatImport.misfits(data, visits, mapping).isEmpty()
    } catch (e: IllegalArgumentException) {
        false
    }

    private fun choose(id: String) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_LOCAL_SERVICE_ID, id))
        finish()
    }

    private fun openEditor(id: String?) {
        if (!ready()) return
        val intent = Intent(this, SeatLocalServiceActivity::class.java)
        id?.let { intent.putExtra(EXTRA_LOCAL_SERVICE_ID, it) }
        if (id == null && pick) this.intent.getStringExtra(EXTRA_STAGED_PATH)?.let { intent.putExtra(EXTRA_STAGED_PATH, it) }
        editor.launch(intent)
    }

    private fun export(id: String, uri: Uri) {
        runOperation({
            val service = SeatJourneyStore(applicationContext).use { it.getLocalService(id) }
                ?: throw IllegalArgumentException(getString(R.string.seat_local_service_missing))
            val stream = contentResolver.openOutputStream(uri, "wt") ?: throw IOException(getString(R.string.seat_export_failed))
            stream.use { it.write(SeatLocalServices.export(service).toByteArray(Charsets.UTF_8)) }
            service.name
        }) { name -> message(getString(R.string.seat_local_service_exported, name)) }
    }

    private fun import(uri: Uri) {
        runOperation({
            val stream = contentResolver.openInputStream(uri) ?: throw IOException(getString(R.string.seat_file_open_error))
            val bytes = stream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= SeatImport.MAX_BYTES) { getString(R.string.seat_file_too_large) }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            SeatJourneyStore(applicationContext).use { it.saveLocalService(SeatLocalServices.parse(bytes)) }
        }) { saved ->
            message(getString(R.string.seat_local_service_imported, saved.name))
            refresh()
        }
    }
}
