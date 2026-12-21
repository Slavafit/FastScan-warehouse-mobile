package com.ocr.fastscan.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.res.ColorStateList
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doOnTextChanged
import androidx.lifecycle.lifecycleScope
import com.ocr.fastscan.R
import com.ocr.fastscan.RegistrationDescription
import com.ocr.fastscan.SettingsActivity
import com.ocr.fastscan.data.model.*
import com.ocr.fastscan.data.ReceiverCacheRepository
import com.ocr.fastscan.data.SenderManager
import com.ocr.fastscan.databinding.FragmentScanBinding
import com.ocr.fastscan.utils.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

import com.ocr.fastscan.databinding.DialogSearchClientBinding

class ScanFragment : BaseFragment() {

    private var _binding: FragmentScanBinding? = null
    private val binding get() = _binding!!

    private val scanLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val value = result.data?.getStringExtra("scan_result") ?: ""
            val mode = result.data?.getStringExtra("scan_mode") ?: ""
            val description = result.data?.getStringExtra("scan_description")
            handleScanResult(mode, value, description)
        }
    }
    private val searchOrderScanLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val value = result.data?.getStringExtra("scan_result").orEmpty()
            if (value.isNotBlank()) {
                soundManager.playScanBeep()
                searchOrder.search(value)
            }
        }
    private val clientCodeVoiceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val activeBinding = _binding ?: return@registerForActivityResult

            val candidates = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                .orEmpty()
            val clientCode = ClientCodeVoiceParser.parse(candidates)
            if (clientCode == null) {
                StatusToast.warning(requireContext(), R.string.voice_client_code_not_recognized, Toast.LENGTH_LONG)
                soundManager.playError()
                return@registerForActivityResult
            }

            activeBinding.etClientCode.setText(clientCode)
            activeBinding.etClientCode.setSelection(clientCode.length)
            fetchClientByKgCode(clientCode)
        }
    private var currentReceiverGuid: String? = null
    private val searchOrder by lazy { SearchOrder(this) }
    private val printHelper by lazy { PrintHelper(requireActivity()) }
    private val senderManager by lazy {
        SenderManager(
            apiService = apiService,
            firebaseManager = firebaseManager,
            context = requireContext()
        )
    }
    private var currentLength: Int = 0
    private var currentWidth: Int = 0
    private var currentHeight: Int = 0
    private var currentVolumetricWeight: Double? = null
    private var isFetchingWeight = false
    private var shouldAutoPrintGeneratedLabel = false
    private var scannedOrderNumber: String? = null
    private var isApplyingScannedTracking = false
    private var contentCountJob: Job? = null
    private var contentItemCount: Int? = null
    private var contentWarningAnimator: ValueAnimator? = null
    private var defaultContentStrokeColor: ColorStateList? = null
    private var defaultContentStrokeWidth: Int = 0

    private val receiverCacheRepository by lazy {
        ReceiverCacheRepository(requireContext(), apiService)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentScanBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        requireActivity().window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding.tvAppVersion.text = getAppVersionText()
        defaultContentStrokeColor = binding.btnContent.strokeColor
        defaultContentStrokeWidth = binding.btnContent.strokeWidth

        binding.etTracking.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {

                val tcode = binding.etTracking.text.toString().trim()
                if (tcode.isNotEmpty()) {
                    fetchOrderInfo(tcode)
                    hideKeyboard(binding.etTracking)
                    true
                } else false
            } else false
        }
        binding.etTracking.doOnTextChanged { _, _, _, _ ->
            if (!isApplyingScannedTracking && scannedOrderNumber != null) {
                setScannedOrderNumber(null)
            }
            scheduleContentCountUpdate()
        }
        parentFragmentManager.setFragmentResultListener(
            OrderContentDialogFragment.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, result ->
            val resultTracking = result.getString(OrderContentDialogFragment.RESULT_TRACKING).orEmpty()
            if (resultTracking.equals(binding.etTracking.text.toString().trim(), ignoreCase = true)) {
                updateContentButton(result.getInt(OrderContentDialogFragment.RESULT_ITEM_COUNT))
            }
        }
        setupButtons()
        showRegistrationDimensions()
        setupClientCodeInput()
        binding.etClientCode.doOnTextChanged { _, _, _, _ -> updateContentWarning() }
        binding.etWeight.doOnTextChanged { _, _, _, _ -> updateContentWarning() }
    }

    private fun getAppVersionText(): String {
        return try {
            val packageInfo = requireContext().packageManager.getPackageInfo(requireContext().packageName, 0)
            getString(
                R.string.app_version_summary,
                packageInfo.versionName ?: "-",
                packageInfo.versionCodeCompat()
            )
        } catch (e: Exception) {
            getString(R.string.app_version_summary, "-", 0L)
        }
    }

    private fun PackageInfo.versionCodeCompat(): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            longVersionCode
        } else {
            @Suppress("DEPRECATION")
            versionCode.toLong()
        }
    }

    private fun setupButtons() {
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }

        binding.btnScanTrack.setOnClickListener {
            ScanUtils.launchCamera(requireContext(), "track", scanLauncher)
        }
        binding.btnScanKg.setOnClickListener {
            ScanUtils.launchCamera(requireContext(), "kg", scanLauncher)
        }
        binding.btnVoiceClientCode.setOnClickListener { startClientCodeVoiceInput() }
        binding.btnScanWeight.setOnClickListener {
            fetchWeightFromServer()
        }

        binding.btnVolumeCalc.setOnClickListener {
            DialogUtils.showVolumeDialog(requireContext()) { result ->
                currentLength = result.length
                currentWidth = result.width
                currentHeight = result.height
                currentVolumetricWeight = result.volumetricWeight
                showRegistrationDimensions()
            }
        }

        // Allow removing dimensions with a long press.
        binding.btnVolumeCalc.setOnLongClickListener {
            clearDimensions()
            Toast.makeText(requireContext(), R.string.dimensions_cleared, Toast.LENGTH_SHORT).show()
            true
        }

        binding.btnGenerateOnza.setOnClickListener {
            val generated = "ONZA${System.currentTimeMillis().toString().takeLast(8)}"
            setScannedOrderNumber(null)
            binding.etTracking.setText(generated)
            binding.btnPrint.visibility = View.VISIBLE
            shouldAutoPrintGeneratedLabel = true
        }

        binding.btnPrint.setOnClickListener {
            printCurrentOrderLabel()
            shouldAutoPrintGeneratedLabel = false
        }

        binding.btnSubmit.setOnClickListener { submitFinalOrder() }
        binding.btnContent.setOnClickListener { openOrderContent() }

        binding.btnGlobalSearch.setOnClickListener {
            searchOrder.showSearchDialog {
                ScanUtils.launchCamera(requireContext(), "track", searchOrderScanLauncher)
            }
        }

        binding.btnSearchClient.setOnClickListener {
            showSearchClientDialog()
        }
    }

    private fun openOrderContent() {
        val track = binding.etTracking.text.toString().trim()
        if (track.isBlank()) {
            StatusToast.warning(requireContext(), R.string.input_track_for_content)
            return
        }
        OrderContentDialogFragment.newInstance(track)
            .show(parentFragmentManager, "order_content")
    }

    private fun scheduleContentCountUpdate() {
        contentCountJob?.cancel()
        contentItemCount = null
        updateContentWarning()
        val track = _binding?.etTracking?.text?.toString()?.trim().orEmpty()
        if (track.isBlank()) {
            updateContentButton(0)
            return
        }
        contentCountJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(300)
            val count = firebaseManager.getOrderContent(track)?.items?.count { it.quantity > 0 } ?: 0
            if (_binding?.etTracking?.text?.toString()?.trim().equals(track, ignoreCase = true)) {
                updateContentButton(count)
            }
        }
    }

    private fun updateContentButton(itemCount: Int) {
        contentItemCount = itemCount
        _binding?.btnContent?.text = if (itemCount > 0) {
            getString(R.string.order_content_with_count, itemCount)
        } else {
            getString(R.string.order_content)
        }
        updateContentWarning()
    }

    private fun updateContentWarning() {
        val activeBinding = _binding ?: return
        val weight = activeBinding.etWeight.text?.toString()
            ?.trim()
            ?.replace(',', '.')
            ?.toDoubleOrNull()
            ?: 0.0
        val registrationReady = activeBinding.etTracking.text?.isNotBlank() == true &&
            activeBinding.etClientCode.text?.isNotBlank() == true &&
            weight > 0.0
        val shouldWarn = registrationReady && contentItemCount == 0
        if (shouldWarn) startContentWarningAnimation() else stopContentWarningAnimation()
    }

    private fun startContentWarningAnimation() {
        if (contentWarningAnimator?.isRunning == true) return
        val activeBinding = _binding ?: return
        val warningColor = ContextCompat.getColor(requireContext(), R.color.delete_icon_tint)
        val dimWarningColor = ColorUtils.setAlphaComponent(warningColor, 70)
        activeBinding.btnContent.strokeWidth = (3 * resources.displayMetrics.density).toInt()
        contentWarningAnimator = ValueAnimator.ofArgb(dimWarningColor, warningColor).apply {
            duration = 650L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { animator ->
                _binding?.btnContent?.strokeColor =
                    ColorStateList.valueOf(animator.animatedValue as Int)
            }
            start()
        }
    }

    private fun stopContentWarningAnimation() {
        contentWarningAnimator?.cancel()
        contentWarningAnimator = null
        _binding?.btnContent?.apply {
            strokeColor = defaultContentStrokeColor
            strokeWidth = defaultContentStrokeWidth
        }
    }

    private fun startClientCodeVoiceInput() {
        val locale = resources.configuration.locales[0]
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_client_code_prompt))
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try {
            clientCodeVoiceLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            StatusToast.warning(requireContext(), R.string.voice_recognition_unavailable, Toast.LENGTH_LONG)
            soundManager.playError()
        }
    }

    private fun clearDimensions() {
        currentLength = 0
        currentWidth = 0
        currentHeight = 0
        currentVolumetricWeight = null
        showRegistrationDimensions()
    }

    private fun showRegistrationDimensions() {
        binding.etLength.setText(currentLength.takeIf { it > 0 }?.toString().orEmpty())
        binding.etWidth.setText(currentWidth.takeIf { it > 0 }?.toString().orEmpty())
        binding.etHeight.setText(currentHeight.takeIf { it > 0 }?.toString().orEmpty())
        binding.tvVolumetricWeight.text = currentVolumetricWeight?.let {
            getString(R.string.volume_weight, it)
        } ?: getString(R.string.volumetric_weight_missing)
    }

    private fun setupClientCodeInput() {
        binding.etClientCode.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        binding.etClientCode.imeOptions = EditorInfo.IME_ACTION_DONE

        binding.etClientCode.addTextChangedListener(object : android.text.TextWatcher {
            private var isUpdating = false
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (isUpdating) return
                isUpdating = true
                val digits = s.toString().replace(Regex("[^0-9]"), "")
                val fullCode = if (digits.isNotEmpty()) "KG$digits" else ""
                if (fullCode != s.toString()) {
                    binding.etClientCode.setText(fullCode)
                    binding.etClientCode.setSelection(fullCode.length)
                }
                isUpdating = false
            }
        })

        binding.etClientCode.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                val code = binding.etClientCode.text.toString().trim()
                if (code.startsWith("KG") && code.length >= 4) {
                    fetchClientByKgCode(code)
                    hideKeyboard(binding.etClientCode)
                    true
                } else {
                    StatusToast.warning(requireContext(), getString(R.string.input_4_numbers))
                    false
                }
            } else false
        }
    }

    private fun handleScanResult(mode: String, value: String, description: String? = null) {
        if (value.isEmpty()) return
        soundManager.playScanBeep()
        when (mode) {
            "barcode", "track" -> {
                shouldAutoPrintGeneratedLabel = false
                isApplyingScannedTracking = true
                setScannedOrderNumber(description)
                binding.etTracking.setText(value)
                isApplyingScannedTracking = false
                fetchOrderInfo(value)
            }
            "kg" -> {
                val cleanCode = value.trim().uppercase()
                binding.etClientCode.setText(cleanCode)
                fetchClientByKgCode(cleanCode)
            }
            "weight" -> binding.etWeight.setText(value)
        }
    }

    private fun setScannedOrderNumber(value: String?) {
        scannedOrderNumber = value?.trim()?.takeIf { it.isNotEmpty() }
        val activeBinding = _binding ?: return
        val orderNumber = scannedOrderNumber
        if (orderNumber == null) {
            activeBinding.tvOrderNumber.text = ""
            activeBinding.tvOrderNumber.visibility = View.GONE
        } else {
            activeBinding.tvOrderNumber.text = getString(R.string.recognized_order_number, orderNumber)
            activeBinding.tvOrderNumber.visibility = View.VISIBLE
        }
    }

    private fun fetchOrderInfo(tcode: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            binding.progressBar.visibility = View.VISIBLE
            try {
                val response = apiService.getOrderDetails(tcode)
                val activeBinding = _binding ?: return@launch
                if (!activeBinding.etTracking.text.toString().trim().equals(tcode, ignoreCase = true)) return@launch
                if (response.isSuccessful && !response.body().isNullOrEmpty()) {
                    val details = response.body()!![0]
                    activeBinding.tvClientName.text = details.clientName ?: getString(R.string.name_not_specified)
                    activeBinding.tvClientName.setTextColor(ContextCompat.getColor(requireContext(), android.R.color.holo_green_dark))
                    activeBinding.etClientCode.setText(details.clientCode ?: "")
                    activeBinding.etWeight.setText(details.grossWeight?.toString() ?: "")
                    
                    // Обновляем UI и внутренние переменные
                    currentLength = details.length ?: 0
                    currentWidth = details.width ?: 0
                    currentHeight = details.height ?: 0
                    
                    currentVolumetricWeight = if (currentLength > 0 && currentWidth > 0 && currentHeight > 0) {
                        details.volumetricWeight?.takeIf { it.isFinite() && it >= 0.0 }
                            ?: RegistrationWeight.calculateVolume(
                                currentLength, currentWidth, currentHeight, requireContext().getVolWeightDivider()
                            )
                    } else null
                    showRegistrationDimensions()
                    
                    activeBinding.cbWithBox.isChecked = details.withBox == "1"
                    currentReceiverGuid = details.userGuid
                    RegistrationDescription.extractOrderNumber(details.stockComment)?.let {
                        setScannedOrderNumber(it)
                    }
                    soundManager.playSuccess()

                    details.description
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { description ->
                            AlertDialog.Builder(requireContext())
                                .setTitle(R.string.order_description_title)
                                .setMessage(description)
                                .setPositiveButton(R.string.ok, null)
                                .show()
                        }
                } else {
                    activeBinding.tvClientName.text = getString(R.string.track_not_found)
                    activeBinding.tvClientName.setTextColor(ContextCompat.getColor(requireContext(), android.R.color.holo_orange_dark))
                    ScanUtils.clearFields(activeBinding, requireContext())
                    clearDimensions()
                }
            } catch (e: Exception) {
                Log.e("FetchInfo", "Error: ${e.message}")
                StatusToast.error(requireContext(), R.string.net_error_short)
            } finally {
                _binding?.progressBar?.visibility = View.GONE
            }
        }
    }

    private fun fetchClientByKgCode(kgCode: String) {
        lifecycleScope.launch {
            binding.progressBar.visibility = View.VISIBLE
            try {
                val response = apiService.getReceiverByCode(kgCode)
                if (response.isSuccessful && response.body() != null) {
                    val receivers = response.body()!!
                    if (receivers.isNotEmpty()) {
                        val first = receivers[0]
                        binding.tvClientName.text = first.fullName?.trim() ?: getString(R.string.name_not_specified)
                        binding.tvClientName.setTextColor(ContextCompat.getColor(requireContext(), android.R.color.holo_green_dark))
                        currentReceiverGuid = first.recieverGuid
                        binding.cbShoesBox.isChecked = first.shoesBox == 1
                        binding.cbBagBox.isChecked = first.bagBox == 1
                        soundManager.playSuccess()
                        if (WeightServerHelper.isAutoWeightEnabled(requireContext())) {
                            fetchWeightFromServer()
                        }
                    } else {
                        binding.tvClientName.text = getString(R.string.client_not_found)
                        binding.tvClientName.setTextColor(ContextCompat.getColor(requireContext(), android.R.color.holo_red_dark))
                        soundManager.playError()
                    }
                }
            } catch (e: Exception) {
                binding.tvClientName.text = getString(R.string.net_error)
                binding.tvClientName.setTextColor(ContextCompat.getColor(requireContext(), android.R.color.holo_red_dark))
            } finally {
                binding.progressBar.visibility = View.GONE
            }
        }
    }

    private fun submitFinalOrder() {
        val track = binding.etTracking.text.toString().trim()
        val kg = binding.etClientCode.text.toString().trim().uppercase()
        val weightStr = binding.etWeight.text.toString().trim()

        if (track.isEmpty() || !kg.startsWith("KG") || weightStr.isEmpty() || currentReceiverGuid == null) {
            StatusToast.warning(requireContext(), getString(R.string.input_all_fields))
            soundManager.playWarning()
            return
        }

        val grossWeight = RegistrationWeight.parseGross(weightStr)
        if (grossWeight == null) {
            StatusToast.warning(requireContext(), getString(R.string.input_weight))
            soundManager.playWarning()
            return
        }

        val req = SaveOrderRequest(
            clientCode = kg,
            clientName = binding.tvClientName.text.toString(),
            trackingNumber = track,
            grossWeight = grossWeight,
            recieverGuid = currentReceiverGuid!!,
            userGuid = currentReceiverGuid!!,
            withBox = if (binding.cbWithBox.isChecked) 1 else 0,
            length = currentLength,
            width  = currentWidth,
            height = currentHeight,
            stockComment = RegistrationDescription.resolve(scannedOrderNumber),
            volumetricWeight = currentVolumetricWeight
        )

        if (grossWeight > 8.0) {
            soundManager.playWarning()
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.weight_limit_title)
                .setMessage(getString(R.string.weight_limit_message, grossWeight))
                .setCancelable(false)
                .setPositiveButton(R.string.weight_limit_positive) { _, _ -> executeSubmit(req) }
                .setNegativeButton(R.string.weight_limit_negative) { _, _ ->
                    binding.etWeight.text?.clear()
                    binding.etWeight.requestFocus()
                }
                .show()
        } else {
            executeSubmit(req)
        }
    }

    private fun executeSubmit(req: SaveOrderRequest) {
        binding.btnSubmit.showSending()

        senderManager.submitOrder(req,
            onSuccess = success@{
                val activeBinding = _binding ?: return@success
                if ((req.length ?: 0) > 0 && (req.width ?: 0) > 0 && (req.height ?: 0) > 0) {
                    firebaseManager.recordDimensionFormFilled()
                }
                viewLifecycleOwner.lifecycleScope.launch {
                    runCatching { firebaseManager.confirmOrderContent(req.trackingNumber) }
                }
                activeBinding.btnSubmit.showSuccess()
                soundManager.playSent()
                Toast.makeText(requireContext(), getString(R.string.order_saved), Toast.LENGTH_SHORT).show()
                printGeneratedLabelIfNeeded(req)
                ScanUtils.clearFieldsAll(activeBinding, requireContext())
                clearDimensions()
                currentReceiverGuid = null
                setScannedOrderNumber(null)
            },
            onError = error@{ error ->
                val activeBinding = _binding ?: return@error
                activeBinding.btnSubmit.showError()
                soundManager.playError()
                StatusToast.error(requireContext(), error, Toast.LENGTH_LONG)
            }
        )
    }

    private fun printCurrentOrderLabel() {
        val currentTracking = binding.etTracking.text.toString().trim()
        if (currentTracking.isEmpty()) {
            StatusToast.warning(requireContext(), R.string.input_track)
            return
        }

        printHelper.printLabel(
            currentTracking,
            binding.etClientCode.text.toString(),
            binding.tvClientName.text.toString(),
            RegistrationWeight.parseGross(binding.etWeight.text.toString()),
            currentLength,
            currentWidth,
            currentHeight,
            currentVolumetricWeight,
            orderNumber = scannedOrderNumber
        )
    }

    private fun printGeneratedLabelIfNeeded(req: SaveOrderRequest) {
        if (!shouldAutoPrintGeneratedLabel || !req.trackingNumber.startsWith("ONZA")) return

        printHelper.printLabel(
            req.trackingNumber,
            req.clientCode,
            req.clientName,
            req.grossWeight,
            req.length,
            req.width,
            req.height,
            req.volumetricWeight,
            orderNumber = RegistrationDescription.extractOrderNumber(req.stockComment)
        )
        shouldAutoPrintGeneratedLabel = false
    }

    private fun showSearchClientDialog() {
        val dialogBinding = DialogSearchClientBinding.inflate(layoutInflater)
        
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.search_client_title)
            .setCancelable(false)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.search, null) // Обработаем клик вручную для скрытия клавиатуры
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            val searchBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            searchBtn.setOnClickListener {
                // Прячем клавиатуру перед выполнением поиска
                hideKeyboard(dialog.currentFocus ?: dialogBinding.root)

                val first = dialogBinding.etFirstName.text.toString().trim()
                val last = dialogBinding.etLastName.text.toString().trim()
                if (first.isNotEmpty() || last.isNotEmpty()) {
                    searchClientByName(first, last)
                    dialog.dismiss()
                } else {
                    StatusToast.warning(requireContext(), getString(R.string.input_name_surname))
                }
            }
        }

        // Позволяем запустить поиск кнопкой Enter/Search на клавиатуре
        val editorActionListener = android.widget.TextView.OnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard(v)
                val first = dialogBinding.etFirstName.text.toString().trim()
                val last = dialogBinding.etLastName.text.toString().trim()
                if (first.isNotEmpty() || last.isNotEmpty()) {
                    searchClientByName(first, last)
                    dialog.dismiss()
                } else {
                    StatusToast.warning(requireContext(), getString(R.string.input_name_surname))
                }
                true
            } else false
        }
        
        dialogBinding.etFirstName.imeOptions = EditorInfo.IME_ACTION_SEARCH
        dialogBinding.etLastName.imeOptions = EditorInfo.IME_ACTION_SEARCH
        dialogBinding.etFirstName.setOnEditorActionListener(editorActionListener)
        dialogBinding.etLastName.setOnEditorActionListener(editorActionListener)

        dialog.show()
    }

    private fun searchClientByName(first: String, last: String) {
        if ((first + last).trim().length < 3) {
            StatusToast.warning(requireContext(), getString(R.string.input_3_chars))
            return
        }

        lifecycleScope.launch {
            binding.progressBar.visibility = View.VISIBLE
            binding.btnSearchClient.isEnabled = false
            try {
                val receivers = getCachedOrLoadReceivers()
                fun filterByName(firstName: String, lastName: String) = receivers.filter {
                    (firstName.isEmpty() || it.firstName?.contains(firstName, ignoreCase = true) == true) &&
                    (lastName.isEmpty() || it.lastName?.contains(lastName, ignoreCase = true) == true)
                }
                val initialMatches = filterByName(first, last)
                val filtered = if (
                    initialMatches.isEmpty() &&
                    first.isNotEmpty() &&
                    last.isNotEmpty() &&
                    !first.equals(last, ignoreCase = true)
                ) {
                    filterByName(last, first)
                } else {
                    initialMatches
                }

                when {
                    filtered.isEmpty() -> {
                        firebaseManager.recordClientSearch(ClientSearchOutcome.NOT_FOUND)
                        StatusToast.warning(requireContext(), getString(R.string.no_client_found))
                        soundManager.playWarning()
                    }
                    filtered.size == 1 -> {
                        firebaseManager.recordClientSearch(ClientSearchOutcome.FOUND)
                        val match = filtered[0]
                        binding.etClientCode.setText(match.clientCode ?: "")
                        binding.etClientCode.onEditorAction(EditorInfo.IME_ACTION_DONE)
                        soundManager.playSuccess()
                    }
                    else -> {
                        firebaseManager.recordClientSearch(ClientSearchOutcome.FOUND)
                        showMultipleResultsDialog(filtered)
                    }
                }
            } catch (e: Exception) {
                firebaseManager.recordClientSearch(ClientSearchOutcome.ERROR)
                StatusToast.error(requireContext(), R.string.net_error_short)
            } finally {
                binding.progressBar.visibility = View.GONE
                binding.btnSearchClient.isEnabled = true
            }
        }
    }

    private suspend fun getCachedOrLoadReceivers(): List<ReceiverItem> {
        return receiverCacheRepository.getReceivers()
    }

    private fun showMultipleResultsDialog(results: List<ReceiverItem>) {
        val items = results.map { "${it.firstName} ${it.lastName} (${it.clientCode})" }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.clients_found)
            .setItems(items) { _, which ->
                val selected = results[which]
                binding.etClientCode.setText(selected.clientCode ?: "")
                binding.etClientCode.onEditorAction(EditorInfo.IME_ACTION_DONE)
                soundManager.playSuccess()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun fetchWeightFromServer() {
        if (isFetchingWeight) return
        isFetchingWeight = true
        binding.btnScanWeight.isEnabled = false
        binding.progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val weightStr = withContext(Dispatchers.IO) { WeightServerHelper.getWeight(requireContext()) }
                if (weightStr != null) {
                    binding.etWeight.setText(weightStr)
                    soundManager.playSuccess()
                } else {
                    StatusToast.error(requireContext(), R.string.weight_fetch_error)
                    soundManager.playError()
                }
            } finally {
                isFetchingWeight = false
                binding.btnScanWeight.isEnabled = true
                binding.progressBar.visibility = View.GONE
            }
        }
    }

    private fun hideKeyboard(view: View) {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }

    override fun onDestroyView() {
        contentCountJob?.cancel()
        stopContentWarningAnimation()
        super.onDestroyView()
        _binding = null
    }
}
