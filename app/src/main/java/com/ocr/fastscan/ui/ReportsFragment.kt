package com.ocr.fastscan.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.doOnTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import com.ocr.fastscan.R
import com.ocr.fastscan.data.model.BoxInPartial
import com.ocr.fastscan.data.model.BoxInventoryReport
import com.ocr.fastscan.data.model.FirestoreShipment
import com.ocr.fastscan.data.model.OrderDetails
import com.ocr.fastscan.data.model.Partial
import com.ocr.fastscan.data.model.UnpackedOrder
import com.ocr.fastscan.databinding.FragmentReportsBinding
import com.ocr.fastscan.utils.FirebaseManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class ReportsFragment : BaseFragment() {
    private var _binding: FragmentReportsBinding? = null
    private val binding get() = _binding!!

    private val unpackedAdapter = UnpackedOrdersAdapter()
    private var allUnpackedOrders = emptyList<UnpackedOrder>()
    private var activeLoadJob: Job? = null
    private var loadRequestId = 0
    private var lastTrackReport = ""
    private var lastWeightReport = ""
    private var selectedYear = Calendar.getInstance().get(Calendar.YEAR)
    private var selectedUnpackedDays = 1

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentReportsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupSections()
        setupUnpackedSection()
        setupTrackSection()
        setupWeightSection()
        showSection(ReportSection.UNPACKED)
    }

    private fun setupSections() {
        binding.reportTypeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            when (checkedId) {
                R.id.btnSectionUnpacked -> showSection(ReportSection.UNPACKED)
                R.id.btnSectionTracks -> showSection(ReportSection.TRACKS)
                R.id.btnSectionWeight -> showSection(ReportSection.WEIGHT)
            }
        }
    }

    private fun showSection(section: ReportSection) {
        binding.sectionUnpacked.visibility = if (section == ReportSection.UNPACKED) View.VISIBLE else View.GONE
        binding.sectionTracks.visibility = if (section == ReportSection.TRACKS) View.VISIBLE else View.GONE
        binding.sectionWeight.visibility = if (section == ReportSection.WEIGHT) View.VISIBLE else View.GONE
    }

    private fun setupUnpackedSection() {
        binding.rvUnpacked.layoutManager = LinearLayoutManager(requireContext())
        binding.rvUnpacked.adapter = unpackedAdapter
        binding.etUnpackedSearch.doOnTextChanged { text, _, _, _ ->
            applyUnpackedFilter(text?.toString().orEmpty())
        }
        binding.chipUnpackedToday.setOnClickListener { selectedUnpackedDays = 1 }
        binding.chipUnpacked3Days.setOnClickListener { selectedUnpackedDays = 3 }
        binding.chipUnpackedWeek.setOnClickListener { selectedUnpackedDays = 7 }
        binding.btnRefreshUnpacked.setOnClickListener { loadUnpackedOrders(selectedUnpackedDays) }
        binding.btnShareUnpackedReport.setOnClickListener {
            shareReport(buildUnpackedReport(unpackedAdapter.currentList))
        }
        binding.tvUnpackedEmpty.text = getString(R.string.select_period_and_get_report)
        binding.tvUnpackedEmpty.visibility = View.VISIBLE
        binding.btnShareUnpackedReport.isEnabled = false
    }

    private fun loadUnpackedOrders(days: Int) {
        launchReportJob {
            val clientCode = ReportsCalculator.clientCodeQuery(
                _binding?.etUnpackedSearch?.text?.toString().orEmpty()
            )
            val cutoffDate = if (days > 0) {
                Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    add(Calendar.DAY_OF_YEAR, -(days - 1))
                }.time
            } else {
                null
            }
            val shipments = if (clientCode != null) {
                firebaseManager.getShipmentsForClientCode(clientCode)
            } else {
                cutoffDate?.let { firebaseManager.getShipmentsAfter(it) }
                    ?: firebaseManager.getAllShipments()
            }
            val packedTrackings = firebaseManager.getBoxEntriesForTrackings(
                shipments.map { it.trackingNumber }
            )
                .mapTo(mutableSetOf()) { ReportsCalculator.normalize(it.orderTracking) }

            allUnpackedOrders = shipments
                .filter {
                    ReportsCalculator.normalize(it.trackingNumber) !in packedTrackings
                }
                .map {
                    UnpackedOrder(
                        trackingNumber = it.trackingNumber,
                        clientName = it.clientName.ifBlank { "—" },
                        clientCode = it.clientCode.ifBlank { "—" },
                        grossWeight = it.weight,
                        registeredAt = it.createdAt,
                        volumetricWeight = it.volumetricWeight
                    )
                }
                .sortedByDescending { it.registeredAt.toDate() }

            _binding?.tvUnpackedEmpty?.text = getString(R.string.no_unpacked_orders)
            applyUnpackedFilter(_binding?.etUnpackedSearch?.text?.toString().orEmpty())
        }
    }

    private fun applyUnpackedFilter(query: String) {
        if (_binding == null) return
        val normalizedQuery = query.trim()
        val filtered = if (normalizedQuery.isBlank()) {
            allUnpackedOrders
        } else {
            allUnpackedOrders.filter { order ->
                order.trackingNumber.contains(normalizedQuery, ignoreCase = true) ||
                    order.clientName.contains(normalizedQuery, ignoreCase = true) ||
                    order.clientCode.contains(normalizedQuery, ignoreCase = true)
            }
        }
        unpackedAdapter.submitList(filtered)
        binding.tvUnpackedSummary.text = unpackedSummary(filtered)
        binding.tvUnpackedEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.btnShareUnpackedReport.isEnabled = filtered.isNotEmpty()
    }

    private fun buildUnpackedReport(orders: List<UnpackedOrder>): String = buildString {
        append(getString(R.string.unpacked_orders_title)).append('\n')
        append(unpackedSummary(orders)).append("\n\n")
        orders.forEach { order ->
            append("• ").append(order.trackingNumber)
                .append(" — ").append(order.clientCode)
                .append(" — ")
                .append(getString(R.string.actual_weight_value, order.grossWeight))
                .append(" | ").append(requireContext().formatVolumetricWeight(order.volumetricWeight)).append('\n')
        }
    }

    private fun unpackedSummary(orders: List<UnpackedOrder>): String =
        getString(R.string.unpacked_report_summary, orders.size, orders.sumOf { it.grossWeight }) + "\n" +
            requireContext().formatVolumetricTotal(ReportsCalculator.volumetricTotal(orders.map { it.volumetricWeight }))

    private fun setupTrackSection() {
        binding.btnTodayReport.setOnClickListener { loadTodayReport() }
        binding.btnPartyReport.setOnClickListener { selectParty() }
        binding.btnBoxContentsReport.setOnClickListener { selectPartyForBoxContents() }
        binding.btnShareTrackReport.setOnClickListener { shareReport(lastTrackReport) }
    }

    private fun loadTodayReport() {
        launchReportJob {
            val start = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val end = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }
            val clientCodeFilter = currentTrackClientCodeFilter()
            val shipments = firebaseManager.getShipmentsAfter(start.time)
                .filter { it.createdAt.toDate().before(end.time) }
                .filter {
                    clientCodeFilter.isBlank() ||
                        ReportsCalculator.normalize(it.clientCode) == clientCodeFilter
                }
            showTrackReport(buildDailyReport(start.time, shipments, clientCodeFilter))
        }
    }

    private fun selectParty() {
        launchReportJob {
            val response = apiService.getPartials(null)
            val parties = response.body().orEmpty().sortedByDescending { it.date_created }
            if (!response.isSuccessful || parties.isEmpty()) {
                showWarningToast(R.string.no_parties_found)
                return@launchReportJob
            }
            val labels = parties.map {
                PartyNumberFormatter.display(it.partial_name).ifBlank { it.partial_code }
            }.toTypedArray()
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.select_party_for_report)
                .setItems(labels) { _, index -> loadPartyReport(parties[index]) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun loadPartyReport(party: Partial) {
        launchReportJob {
            val clientCodeFilter = currentTrackClientCodeFilter()
            val boxesResponse = apiService.getBoxesInPartial(party.guid)
            val boxes = boxesResponse.body().orEmpty()
            if (!boxesResponse.isSuccessful) {
                showErrorToast(R.string.error_load_boxes_short)
                return@launchReportJob
            }
            val ordersByBox = loadOrdersByBox(boxes)
            val orders = ordersByBox.values.flatten().filter {
                clientCodeFilter.isBlank() ||
                    ReportsCalculator.normalize(it.clientCode.orEmpty()) == clientCodeFilter
            }
            val partyReport = buildPartyReport(
                party = party,
                boxWeight = boxes.sumOf { it.gross_weight },
                boxVolumetricTotal = ReportsCalculator.volumetricTotal(
                    boxes.map { box -> box.v_weight.takeIf { it > 0.0 } }
                ),
                orders = orders,
                boxCount = boxes.size,
                clientCodeFilter = clientCodeFilter
            )
            // Build the inventory from the same tracking list shown inside each box.
            // Saved snapshots are kept for recovery, but must not override the current box list.
            val inventories = buildLiveBoxInventoryReports(party, boxes, ordersByBox)
            showTrackReport(appendBoxContents(partyReport, inventories))
        }
    }

    private fun selectPartyForBoxContents() {
        launchReportJob {
            val response = apiService.getPartials(null)
            val parties = response.body().orEmpty().sortedByDescending { it.date_created }
            if (!response.isSuccessful || parties.isEmpty()) {
                showWarningToast(R.string.no_parties_found)
                return@launchReportJob
            }
            val labels = parties.map {
                PartyNumberFormatter.display(it.partial_name).ifBlank { it.partial_code }
            }.toTypedArray()
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.select_party_for_report)
                .setItems(labels) { _, index -> loadBoxContentsReport(parties[index]) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun loadBoxContentsReport(party: Partial) {
        launchReportJob {
            val boxesResponse = apiService.getBoxesInPartial(party.guid)
            val reports = if (boxesResponse.isSuccessful) {
                val boxes = boxesResponse.body().orEmpty()
                buildLiveBoxInventoryReports(party, boxes, loadOrdersByBox(boxes))
            } else {
                firebaseManager.getBoxInventoryReports(party.guid)
            }
            if (reports.isEmpty()) {
                showTrackReport(getString(R.string.no_box_contents_reports))
                return@launchReportJob
            }
            showTrackReport(
                BoxInventoryFormatter.formatCombinedReport(
                    partyName = PartyNumberFormatter.display(party.partial_name)
                        .ifBlank { party.partial_code },
                    reports = reports
                )
            )
        }
    }

    private suspend fun CoroutineScope.loadOrdersByBox(
        boxes: List<BoxInPartial>
    ): Map<BoxInPartial, List<OrderDetails>> = boxes.chunked(4).flatMap { chunk ->
        chunk.map { box ->
            async {
                val response = apiService.getOrderDetailsBox(box.tracking_code)
                box to if (response.isSuccessful) response.body().orEmpty() else emptyList()
            }
        }.awaitAll()
    }.toMap()

    private suspend fun buildLiveBoxInventoryReports(
        party: Partial,
        boxes: List<BoxInPartial>,
        ordersByBox: Map<BoxInPartial, List<OrderDetails>>
    ): List<BoxInventoryReport> {
        val trackings = ordersByBox.values
            .flatten()
            .mapNotNull { it.trackingNumber?.trim()?.takeIf(String::isNotBlank) }
            .map(FirebaseManager::normalizeTracking)
            .distinct()
        val contentsByTracking = firebaseManager.getOrderContents(trackings)
        if (contentsByTracking.size < trackings.size && isAdded) {
            showWarningToast(
                getString(
                    R.string.inventory_coverage_warning,
                    contentsByTracking.size,
                    trackings.size
                )
            )
        }
        val partyName = PartyNumberFormatter.display(party.partial_name).ifBlank { party.partial_code }
        return boxes.map { box ->
            val contents = ordersByBox[box].orEmpty().mapNotNull { order ->
                contentsByTracking[FirebaseManager.normalizeTracking(order.trackingNumber.orEmpty())]
            }
            BoxInventoryFormatter.createReport(
                partyGuid = party.guid,
                partyName = partyName,
                boxTracking = box.tracking_code,
                contents = contents
            )
        }
    }

    private fun appendBoxContents(
        partyReport: String,
        inventories: List<BoxInventoryReport>
    ): String = if (inventories.isEmpty()) {
        partyReport
    } else {
        partyReport + "\n\nBOX CONTENTS\n\n" +
            inventories.joinToString(
                "\n\n────────────────\n\n",
                transform = BoxInventoryFormatter::formatBoxSection
            )
    }

    private fun buildDailyReport(
        date: Date,
        shipments: List<FirestoreShipment>,
        clientCodeFilter: String
    ): String {
        var title = getString(
            R.string.daily_report_title,
            SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(date)
        )
        if (clientCodeFilter.isNotBlank()) {
            title += "\n" + getString(R.string.report_client_filter_applied, clientCodeFilter)
        }
        return buildClientReport(
            title,
            shipments.map {
                ReportOrder(it.clientCode, it.clientName, it.trackingNumber, it.weight, it.volumetricWeight)
            }
        )
    }

    private fun buildPartyReport(
        party: Partial,
        boxWeight: Double,
        boxVolumetricTotal: VolumetricWeightTotal,
        orders: List<OrderDetails>,
        boxCount: Int,
        clientCodeFilter: String
    ): String {
        val partyNumber = PartyNumberFormatter.display(party.partial_name).ifBlank { party.partial_code }
        var header = getString(R.string.party_report_title, partyNumber) + "\n" +
            getString(R.string.party_report_box_summary, boxCount, boxWeight) + "\n" +
            getString(R.string.report_box_volume_line, requireContext().formatVolumetricTotal(boxVolumetricTotal))
        if (clientCodeFilter.isNotBlank()) {
            header += "\n" + getString(R.string.report_client_filter_applied, clientCodeFilter)
        }
        return buildClientReport(
            header,
            orders.map {
                ReportOrder(
                    it.clientCode.orEmpty(),
                    it.clientName.orEmpty(),
                    it.trackingNumber.orEmpty(),
                    it.grossWeight ?: 0.0,
                    it.volumetricWeight
                )
            }
        )
    }

    private fun buildClientReport(title: String, orders: List<ReportOrder>): String = buildString {
        append(title).append('\n')
        append(getString(R.string.report_totals, orders.size, orders.sumOf { it.weight })).append('\n')
        append(requireContext().formatVolumetricTotal(ReportsCalculator.volumetricTotal(orders.map { it.volumetricWeight })))
            .append('\n')
        append("────────────────\n")
        orders.groupBy { it.clientCode.ifBlank { "—" } }
            .toSortedMap()
            .forEach { (clientCode, clientOrders) ->
                val clientName = clientOrders.firstNotNullOfOrNull {
                    it.clientName.takeIf(String::isNotBlank)
                }
                append(clientCode)
                if (clientName != null) append(" — ").append(clientName)
                append('\n')
                append(
                    getString(
                        R.string.report_client_summary,
                        clientOrders.size,
                        clientOrders.sumOf { it.weight }
                    )
                ).append('\n')
                append(requireContext().formatVolumetricTotal(ReportsCalculator.volumetricTotal(clientOrders.map { it.volumetricWeight })))
                    .append('\n')
                clientOrders.forEach {
                    append("• ").append(it.tracking).append(" — ")
                        .append(getString(R.string.actual_weight_value, it.weight))
                        .append(" | ").append(requireContext().formatVolumetricWeight(it.volumetricWeight)).append('\n')
                }
                append('\n')
            }
    }

    private fun showTrackReport(report: String) {
        lastTrackReport = report
        _binding?.tvTrackReport?.text = report
        _binding?.btnShareTrackReport?.isEnabled = report.isNotBlank()
    }

    private fun currentTrackClientCodeFilter(): String =
        ReportsCalculator.normalize(_binding?.etClientCodeFilter?.text?.toString().orEmpty())

    private fun setupWeightSection() {
        updateWeightYear()
        resetWeightReport()
        binding.btnPreviousYear.setOnClickListener {
            selectedYear--
            updateWeightYear()
            resetWeightReport()
        }
        binding.btnNextYear.setOnClickListener {
            selectedYear++
            updateWeightYear()
            resetWeightReport()
        }
        binding.etWeightClientCodeFilter.doOnTextChanged { _, _, _, _ -> resetWeightReport() }
        binding.btnWeightReport.setOnClickListener { loadMonthlyWeightReport() }
        binding.btnShareWeightReport.setOnClickListener { shareReport(lastWeightReport) }
    }

    private fun updateWeightYear() {
        _binding?.tvWeightYear?.text = selectedYear.toString()
    }

    private fun resetWeightReport() {
        lastWeightReport = ""
        _binding?.tvWeightReport?.text = getString(R.string.select_year_and_get_report)
        _binding?.btnShareWeightReport?.isEnabled = false
    }

    private fun loadMonthlyWeightReport() {
        launchReportJob {
            val clientFilter = ReportsCalculator.normalize(
                _binding?.etWeightClientCodeFilter?.text?.toString().orEmpty()
            )
            val shipments = firebaseManager.getAllShipments().map {
                ReportShipmentRecord(
                    tracking = it.trackingNumber,
                    clientCode = it.clientCode,
                    weight = it.weight,
                    registeredAt = it.createdAt.toDate(),
                    volumetricWeight = it.volumetricWeight
                )
            }
            val packedTrackings = firebaseManager.getAllBoxEntries()
                .mapTo(mutableSetOf()) { it.orderTracking }
            val summaries = ReportsCalculator.monthlyWeight(
                shipments = shipments,
                packedTrackings = packedTrackings,
                year = selectedYear,
                clientCodeFilter = clientFilter
            )
            lastWeightReport = buildMonthlyWeightReport(summaries, clientFilter)
            _binding?.tvWeightReport?.text = lastWeightReport
            _binding?.btnShareWeightReport?.isEnabled = summaries.isNotEmpty()
        }
    }

    private fun buildMonthlyWeightReport(
        summaries: List<MonthlyWeightSummary>,
        clientFilter: String
    ): String = buildString {
        append(getString(R.string.monthly_weight_report_title, selectedYear)).append('\n')
        if (clientFilter.isNotBlank()) {
            append(getString(R.string.report_client_filter_applied, clientFilter)).append('\n')
        }
        if (summaries.isEmpty()) {
            append('\n').append(getString(R.string.no_report_data))
            return@buildString
        }
        append(
            getString(
                R.string.monthly_weight_year_total,
                summaries.sumOf { it.orderCount },
                summaries.sumOf { it.totalWeight },
                summaries.sumOf { it.packedWeight },
                summaries.sumOf { it.unpackedWeight }
            )
        ).append('\n')
        append(monthlyVolumeLines(
            ReportsCalculator.combineVolumetricTotals(summaries.map { it.totalVolumeWeight }),
            ReportsCalculator.combineVolumetricTotals(summaries.map { it.packedVolumeWeight }),
            ReportsCalculator.combineVolumetricTotals(summaries.map { it.unpackedVolumeWeight })
        )).append("\n────────────────\n")

        val monthNames = DateFormatSymbols.getInstance(Locale.getDefault()).months
        summaries.forEach { summary ->
            val monthName = monthNames[summary.month - 1].replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
            }
            append(
                getString(
                    R.string.monthly_weight_month_summary,
                    monthName,
                    summary.orderCount,
                    summary.totalWeight,
                    summary.packedWeight,
                    summary.unpackedWeight
                )
            ).append('\n')
            append(monthlyVolumeLines(summary.totalVolumeWeight, summary.packedVolumeWeight, summary.unpackedVolumeWeight))
                .append("\n\n")
        }
    }

    private fun monthlyVolumeLines(
        total: VolumetricWeightTotal,
        packed: VolumetricWeightTotal,
        unpacked: VolumetricWeightTotal
    ): String = requireContext().formatVolumetricTotal(total) + "\n" +
        getString(R.string.report_packed_volume_line, requireContext().formatVolumetricTotal(packed)) + "\n" +
        getString(R.string.report_unpacked_volume_line, requireContext().formatVolumetricTotal(unpacked))

    private fun launchReportJob(block: suspend CoroutineScope.() -> Unit) {
        val requestId = ++loadRequestId
        activeLoadJob?.cancel()
        activeLoadJob = launchOnViewLifecycle {
            setLoading(true)
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("ReportsFragment", "Report loading failed", e)
                showErrorToast(R.string.report_load_error)
            } finally {
                if (requestId == loadRequestId) setLoading(false)
            }
        }
    }

    private fun shareReport(report: String) {
        if (report.isBlank()) {
            showWarningToast(R.string.no_data_to_send)
            return
        }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, report)
        }, getString(R.string.share_report)))
    }

    private fun setLoading(loading: Boolean) {
        val activeBinding = _binding ?: return
        activeBinding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        activeBinding.btnRefreshUnpacked.isEnabled = !loading
        activeBinding.btnTodayReport.isEnabled = !loading
        activeBinding.btnPartyReport.isEnabled = !loading
        activeBinding.btnBoxContentsReport.isEnabled = !loading
        activeBinding.btnWeightReport.isEnabled = !loading
        activeBinding.btnPreviousYear.isEnabled = !loading
        activeBinding.btnNextYear.isEnabled = !loading
        activeBinding.etWeightClientCodeFilter.isEnabled = !loading
        activeBinding.chipUnpackedToday.isEnabled = !loading
        activeBinding.chipUnpacked3Days.isEnabled = !loading
        activeBinding.chipUnpackedWeek.isEnabled = !loading
    }

    override fun onDestroyView() {
        loadRequestId++
        activeLoadJob?.cancel()
        _binding?.rvUnpacked?.adapter = null
        super.onDestroyView()
        _binding = null
    }

    private enum class ReportSection { UNPACKED, TRACKS, WEIGHT }

    private data class ReportOrder(
        val clientCode: String,
        val clientName: String,
        val tracking: String,
        val weight: Double,
        val volumetricWeight: Double?
    )
}
