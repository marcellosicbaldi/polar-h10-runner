package com.example.polarh10streamer

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.polar.androidcommunications.api.ble.model.DisInfo
import com.polar.sdk.api.PolarBleApi
import com.polar.sdk.api.PolarBleApiCallback
import com.polar.sdk.api.PolarBleApiDefaultImpl
import com.polar.sdk.api.model.EcgSample
import com.polar.sdk.api.model.PolarDeviceInfo
import com.polar.sdk.api.model.PolarHealthThermometerData
import com.polar.sdk.api.model.PolarSensorSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : Activity() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val api: PolarBleApi by lazy {
        PolarBleApiDefaultImpl.defaultImplementation(
            applicationContext,
            setOf(
                PolarBleApi.PolarBleSdkFeature.FEATURE_DEVICE_INFO,
                PolarBleApi.PolarBleSdkFeature.FEATURE_BATTERY_INFO,
                PolarBleApi.PolarBleSdkFeature.FEATURE_POLAR_ONLINE_STREAMING
            )
        )
    }

    private lateinit var deviceIdInput: EditText
    private lateinit var connectButton: Button
    private lateinit var autoConnectButton: Button
    private lateinit var disconnectButton: Button
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var statusText: TextView
    private lateinit var batteryText: TextView
    private lateinit var streamText: TextView
    private lateinit var sampleText: TextView
    private lateinit var settingsText: TextView
    private lateinit var liveRunText: TextView
    private lateinit var reportTitle: TextView
    private lateinit var reportSummaryText: TextView
    private lateinit var reportTrendChart: RunTrendChartView
    private lateinit var reportTrendText: TextView
    private lateinit var logText: TextView
    private lateinit var ecgChart: SignalChartView
    private lateinit var accChart: SignalChartView

    private val runningAnalyzer = RunningDynamicsAnalyzer()
    private var connectedDeviceId: String? = null
    private var onlineStreamingReady = false
    private var runSessionActive = false
    private var ecgJob: Job? = null
    private var accJob: Job? = null
    private var autoConnectJob: Job? = null
    private var ecgSamples = 0L
    private var accSamples = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        configurePolarCallbacks()
        requestBlePermissionsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        api.foregroundEntered()
    }

    override fun onDestroy() {
        stopStreams(finalizeSession = false)
        autoConnectJob?.cancel()
        api.shutDown()
        appScope.cancel()
        super.onDestroy()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(18))
            setBackgroundColor(color("#F6F7FB"))
        }

        val scrollView = ScrollView(this).apply {
            addView(root)
        }

        root.addView(title("Polar H10 Runner", 30f))
        root.addView(subtitle("Raw H10 ACC streaming with simple running dynamics"))

        root.addView(label("Device ID"))
        deviceIdInput = EditText(this).apply {
            hint = "e.g. 12345678"
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(17))
            setTextColor(color("#111827"))
            setHintTextColor(color("#6B7280"))
            setBackgroundColor(Color.WHITE)
            setPadding(dp(12), 0, dp(12), 0)
        }
        root.addView(deviceIdInput, fullWidth(dp(52)))

        connectButton = Button(this).apply {
            text = "Connect by ID"
            setOnClickListener { connectByDeviceId() }
        }
        autoConnectButton = Button(this).apply {
            text = "Auto Connect Nearby H10"
            setOnClickListener { autoConnectH10() }
        }
        disconnectButton = Button(this).apply {
            text = "Disconnect"
            isEnabled = false
            setOnClickListener { disconnect() }
        }
        root.addView(buttonRow(connectButton, autoConnectButton))
        root.addView(disconnectButton, fullWidth(dp(48)))

        statusText = metric("Status", "Idle")
        batteryText = metric("Battery", "-")
        streamText = metric("Streaming", "Stopped")
        sampleText = metric("Samples", "ECG 0 | ACC 0")
        settingsText = metric("Settings", "-")
        liveRunText = metric("Run Dynamics", "No session")
        root.addView(statusText)
        root.addView(batteryText)
        root.addView(streamText)
        root.addView(sampleText)
        root.addView(settingsText)
        root.addView(liveRunText)

        startButton = Button(this).apply {
            text = "Start Run Session"
            isEnabled = false
            setOnClickListener { startStreams() }
        }
        stopButton = Button(this).apply {
            text = "Stop + Report"
            isEnabled = false
            setOnClickListener { stopStreams(finalizeSession = true) }
        }
        root.addView(buttonRow(startButton, stopButton))

        root.addView(sectionLabel("ECG"))
        ecgChart = SignalChartView(this).apply {
            configure(
                lineColors = intArrayOf(color("#DC2626")),
                minValue = -2000f,
                maxValue = 2000f,
                zeroCentered = true
            )
        }
        root.addView(ecgChart, fullWidth(dp(190)))

        root.addView(sectionLabel("ACC"))
        accChart = SignalChartView(this).apply {
            configure(
                lineColors = intArrayOf(color("#2563EB"), color("#16A34A"), color("#F97316")),
                minValue = -2200f,
                maxValue = 2200f,
                zeroCentered = true
            )
        }
        root.addView(accChart, fullWidth(dp(190)))

        reportTitle = sectionLabel("Run Report").apply {
            visibility = View.GONE
        }
        reportSummaryText = TextView(this).apply {
            visibility = View.GONE
            textSize = 15f
            setTextColor(color("#1F2937"))
            setPadding(0, dp(4), 0, dp(6))
        }
        reportTrendChart = RunTrendChartView(this).apply {
            visibility = View.GONE
        }
        reportTrendText = TextView(this).apply {
            visibility = View.GONE
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(color("#374151"))
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(reportTitle)
        root.addView(reportSummaryText, fullWidth(ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(reportTrendChart, fullWidth(dp(260)))
        root.addView(reportTrendText, fullWidth(ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(sectionLabel("Log"))
        logText = TextView(this).apply {
            text = ""
            setTextColor(color("#374151"))
            textSize = 13f
            setPadding(0, dp(6), 0, 0)
        }
        root.addView(logText, fullWidth(ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(scrollView)
        updateStatus("Idle")
    }

    private fun configurePolarCallbacks() {
        api.setApiLogger { message ->
            runOnUiThread { appendLog("SDK: $message") }
        }
        api.setApiCallback(object : PolarBleApiCallback() {
            override fun blePowerStateChanged(powered: Boolean) {
                runOnUiThread {
                    appendLog("Bluetooth power: ${if (powered) "on" else "off"}")
                    if (!powered) updateStatus("Bluetooth is off")
                }
            }

            override fun deviceConnecting(polarDeviceInfo: PolarDeviceInfo) {
                runOnUiThread {
                    connectedDeviceId = polarDeviceInfo.deviceId
                    updateStatus("Connecting to ${polarDeviceInfo.deviceId}")
                    appendLog("Connecting: ${polarDeviceInfo.deviceId}")
                }
            }

            override fun deviceConnected(polarDeviceInfo: PolarDeviceInfo) {
                runOnUiThread {
                    connectedDeviceId = polarDeviceInfo.deviceId
                    onlineStreamingReady = api.isFeatureReady(
                        polarDeviceInfo.deviceId,
                        PolarBleApi.PolarBleSdkFeature.FEATURE_POLAR_ONLINE_STREAMING
                    )
                    updateStatus("Connected to ${polarDeviceInfo.deviceId}")
                    appendLog("Connected: ${polarDeviceInfo.deviceId}")
                    refreshButtons()
                }
            }

            override fun deviceDisconnected(polarDeviceInfo: PolarDeviceInfo) {
                runOnUiThread {
                    stopStreams(finalizeSession = false)
                    connectedDeviceId = null
                    onlineStreamingReady = false
                    updateStatus("Disconnected")
                    batteryText.text = "Battery: -"
                    appendLog("Disconnected: ${polarDeviceInfo.deviceId}")
                    refreshButtons()
                }
            }

            override fun bleSdkFeatureReady(
                identifier: String,
                feature: PolarBleApi.PolarBleSdkFeature
            ) {
                runOnUiThread {
                    appendLog("Feature ready: $feature")
                    if (feature == PolarBleApi.PolarBleSdkFeature.FEATURE_POLAR_ONLINE_STREAMING) {
                        onlineStreamingReady = true
                        updateStatus("Ready for run session")
                        refreshButtons()
                    }
                }
            }

            override fun bleSdkFeaturesReadiness(
                identifier: String,
                ready: List<PolarBleApi.PolarBleSdkFeature>,
                unavailable: List<PolarBleApi.PolarBleSdkFeature>
            ) {
                runOnUiThread {
                    appendLog("Ready features: ${ready.joinToString()}")
                    if (unavailable.isNotEmpty()) {
                        appendLog("Unavailable features: ${unavailable.joinToString()}")
                    }
                }
            }

            override fun batteryLevelReceived(identifier: String, level: Int) {
                runOnUiThread {
                    batteryText.text = "Battery: $level%"
                }
            }

            override fun disInformationReceived(identifier: String, disInfo: DisInfo) {
                runOnUiThread {
                    appendLog("Device info: ${disInfo.key}=${disInfo.value}")
                }
            }

            override fun htsNotificationReceived(
                identifier: String,
                data: PolarHealthThermometerData
            ) = Unit
        })
    }

    private fun requestBlePermissionsIfNeeded() {
        val required = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        if (required.isNotEmpty()) {
            requestPermissions(required.toTypedArray(), BLE_PERMISSION_REQUEST)
        } else {
            appendLog("Bluetooth permissions granted")
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == BLE_PERMISSION_REQUEST) {
            val granted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            appendLog(if (granted) "Bluetooth permissions granted" else "Bluetooth permissions denied")
            refreshButtons()
        }
    }

    private fun connectByDeviceId() {
        if (!ensureBluetoothReady()) return
        val identifier = deviceIdInput.text.toString().trim()
        if (identifier.isBlank()) {
            appendLog("Enter the H10 device ID printed on the sensor, or use auto connect.")
            return
        }

        try {
            updateStatus("Connecting to $identifier")
            api.connectToDevice(identifier)
        } catch (throwable: Throwable) {
            appendLog("Connect failed: ${throwable.message ?: throwable.javaClass.simpleName}")
            updateStatus("Connect failed")
        }
    }

    private fun autoConnectH10() {
        if (!ensureBluetoothReady()) return
        autoConnectJob?.cancel()
        autoConnectJob = appScope.launch {
            try {
                updateStatus("Searching for nearby H10")
                appendLog("Auto-connect started")
                withContext(Dispatchers.IO) {
                    api.autoConnectToDevice(
                        rssiLimit = -60,
                        service = null,
                        polarDeviceType = "H10"
                    )
                }
            } catch (throwable: Throwable) {
                appendLog("Auto-connect failed: ${throwable.message ?: throwable.javaClass.simpleName}")
                updateStatus("Auto-connect failed")
            }
        }
    }

    private fun disconnect() {
        val deviceId = connectedDeviceId ?: deviceIdInput.text.toString().trim()
        stopStreams(finalizeSession = false)
        if (deviceId.isNotBlank()) {
            try {
                api.disconnectFromDevice(deviceId)
            } catch (throwable: Throwable) {
                appendLog("Disconnect failed: ${throwable.message ?: throwable.javaClass.simpleName}")
            }
        }
    }

    private fun startStreams() {
        val deviceId = connectedDeviceId
        if (deviceId == null) {
            appendLog("Connect to the H10 before starting streams.")
            return
        }
        if (!onlineStreamingReady) {
            appendLog("Online streaming is not ready yet.")
            return
        }

        stopStreams(finalizeSession = false)
        hideReport()
        runningAnalyzer.reset()
        runSessionActive = true
        ecgSamples = 0
        accSamples = 0
        ecgChart.clear()
        accChart.clear()
        updateStatus("Run session starting")
        streamText.text = "Streaming: Starting"
        sampleText.text = "Samples: ECG 0 | ACC 0"
        settingsText.text = "Settings: requesting..."
        liveRunText.text = "Run Dynamics: Run: 00:00 | cadence -- spm | steps 0 | RMS 0.00 g | variability --"
        refreshButtons()

        appScope.launch {
            try {
                val available = withContext(Dispatchers.IO) {
                    api.getAvailableOnlineStreamDataTypes(deviceId)
                }
                appendLog("Available streams: ${available.joinToString()}")

                if (PolarBleApi.PolarDeviceDataType.ECG in available) {
                    startEcg(deviceId)
                } else {
                    appendLog("ECG is not available on this device/session.")
                }

                if (PolarBleApi.PolarDeviceDataType.ACC in available) {
                    startAcc(deviceId)
                } else {
                    appendLog("ACC is not available; running dynamics need ACC.")
                }

                streamText.text = "Streaming: ECG ${if (ecgJob != null) "on" else "off"} | ACC ${if (accJob != null) "on" else "off"}"
                if (accJob == null) {
                    runSessionActive = false
                    updateStatus("ACC unavailable")
                } else {
                    updateStatus("Run session active")
                }
                refreshButtons()
            } catch (throwable: Throwable) {
                appendLog("Stream start failed: ${throwable.message ?: throwable.javaClass.simpleName}")
                streamText.text = "Streaming: failed"
                runSessionActive = false
                refreshButtons()
            }
        }
    }

    private suspend fun startEcg(deviceId: String) {
        val settings = withContext(Dispatchers.IO) {
            api.requestStreamSettings(deviceId, PolarBleApi.PolarDeviceDataType.ECG).maxSettings()
        }
        appendLog("ECG settings: ${settings.formatSettings()}")

        ecgJob = appScope.launch {
            updateSettingsText()
            api.startEcgStreaming(deviceId, settings)
                .catch { throwable ->
                    appendLog("ECG stream error: ${throwable.message ?: throwable.javaClass.simpleName}")
                    ecgJob = null
                    refreshButtons()
                }
                .collect { data ->
                    val voltages = data.samples.mapNotNull { sample ->
                        (sample as? EcgSample)?.voltage?.toFloat()
                    }
                    ecgSamples += voltages.size
                    ecgChart.addSeriesSamples(voltages)
                    updateSampleText()
                }
        }
    }

    private suspend fun startAcc(deviceId: String) {
        val settings = withContext(Dispatchers.IO) {
            api.requestStreamSettings(deviceId, PolarBleApi.PolarDeviceDataType.ACC).maxSettings()
        }
        appendLog("ACC settings: ${settings.formatSettings()}")

        accJob = appScope.launch {
            updateSettingsText()
            api.startAccStreaming(deviceId, settings)
                .catch { throwable ->
                    appendLog("ACC stream error: ${throwable.message ?: throwable.javaClass.simpleName}")
                    accJob = null
                    refreshButtons()
                }
                .collect { data ->
                    var latestMetrics: RunningLiveMetrics? = null
                    val points = data.samples.map { sample ->
                        latestMetrics = runningAnalyzer.addSample(
                            timestampNs = sample.timeStamp,
                            xMilliG = sample.x,
                            yMilliG = sample.y,
                            zMilliG = sample.z
                        )
                        floatArrayOf(sample.x.toFloat(), sample.y.toFloat(), sample.z.toFloat())
                    }
                    accSamples += points.size
                    accChart.addMultiSeriesSamples(points)
                    updateSampleText()
                    latestMetrics?.let { liveRunText.text = "Run Dynamics: ${it.format()}" }
                }
        }
    }

    private fun stopStreams(finalizeSession: Boolean) {
        val shouldReport = finalizeSession && runSessionActive
        ecgJob?.cancel()
        accJob?.cancel()
        ecgJob = null
        accJob = null
        runSessionActive = false
        streamText.text = "Streaming: Stopped"
        if (shouldReport) {
            val report = runningAnalyzer.finish()
            showReport(report)
            updateStatus("Run report ready")
        }
        refreshButtons()
    }

    private fun ensureBluetoothReady(): Boolean {
        val missingPermissions = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        ).any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        if (missingPermissions) {
            requestBlePermissionsIfNeeded()
            return false
        }

        val bluetoothManager = getSystemService(BluetoothManager::class.java)
        val adapter: BluetoothAdapter? = bluetoothManager?.adapter
        if (adapter?.isEnabled != true) {
            updateStatus("Bluetooth is off")
            appendLog("Turn on Bluetooth on the phone.")
            return false
        }

        return true
    }

    private fun refreshButtons() {
        val hasPermissions = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        ).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        val connected = connectedDeviceId != null
        val streaming = ecgJob != null || accJob != null || runSessionActive

        connectButton.isEnabled = hasPermissions && !connected
        autoConnectButton.isEnabled = hasPermissions && !connected
        disconnectButton.isEnabled = connected
        startButton.isEnabled = connected && onlineStreamingReady && !streaming
        stopButton.isEnabled = streaming
    }

    private fun updateStatus(status: String) {
        statusText.text = "Status: $status"
        refreshButtons()
    }

    private fun updateSampleText() {
        sampleText.text = String.format(Locale.US, "Samples: ECG %,d | ACC %,d", ecgSamples, accSamples)
    }

    private fun updateSettingsText() {
        val ecgState = if (ecgJob != null) "ECG ready" else "ECG pending"
        val accState = if (accJob != null) "ACC ready" else "ACC pending"
        settingsText.text = "Settings: $ecgState | $accState"
    }

    private fun hideReport() {
        reportTitle.visibility = View.GONE
        reportSummaryText.visibility = View.GONE
        reportTrendChart.visibility = View.GONE
        reportTrendText.visibility = View.GONE
        reportTrendChart.setMinutes(emptyList())
    }

    private fun showReport(report: RunningReport) {
        reportTitle.visibility = View.VISIBLE
        reportSummaryText.visibility = View.VISIBLE
        reportTrendChart.visibility = View.VISIBLE
        reportTrendText.visibility = View.VISIBLE
        reportSummaryText.text = report.summaryText()
        reportTrendChart.setMinutes(report.minuteMetrics)
        reportTrendText.text = report.minuteTableText()
        liveRunText.text = "Run Dynamics: complete | ${formatDuration(report.durationSeconds)} | steps ${report.estimatedSteps}"
    }

    private fun appendLog(message: String) {
        val current = logText.text.toString()
        val next = if (current.isBlank()) message else "$message\n$current"
        logText.text = next.lineSequence().take(14).joinToString("\n")
    }

    private fun PolarSensorSetting.formatSettings(): String =
        settings.entries.joinToString { (key, value) -> "${key.name}=${value.joinToString("/")}" }

    private fun title(text: String, size: Float): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color("#111827"))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(2))
        }

    private fun subtitle(text: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(color("#4B5563"))
            setPadding(0, 0, 0, dp(18))
        }

    private fun label(text: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(color("#374151"))
            setPadding(0, 0, 0, dp(6))
        }

    private fun sectionLabel(text: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(color("#111827"))
            setPadding(0, dp(18), 0, dp(8))
        }

    private fun metric(label: String, value: String): TextView =
        TextView(this).apply {
            text = "$label: $value"
            textSize = 15f
            setTextColor(color("#1F2937"))
            setPadding(0, dp(8), 0, 0)
        }

    private fun buttonRow(first: Button, second: Button): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
            addView(first, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) })
            addView(second, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
        }

    private fun fullWidth(height: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply {
            topMargin = dp(6)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun color(hex: String): Int = Color.parseColor(hex)

    companion object {
        private const val BLE_PERMISSION_REQUEST = 2001
    }
}

class SignalChartView(context: android.content.Context) : View(context) {
    private val series = Array(3) { ArrayDeque<Float>() }
    private var lineColors = intArrayOf(Color.RED)
    private var minValue = -1f
    private var maxValue = 1f
    private var zeroCentered = true

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D1D5DB")
        strokeWidth = 1f
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9CA3AF")
        strokeWidth = 1.5f
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    fun configure(
        lineColors: IntArray,
        minValue: Float,
        maxValue: Float,
        zeroCentered: Boolean
    ) {
        this.lineColors = lineColors
        this.minValue = minValue
        this.maxValue = maxValue
        this.zeroCentered = zeroCentered
    }

    fun addSeriesSamples(samples: List<Float>) {
        samples.forEach { addValue(0, it) }
        invalidate()
    }

    fun addMultiSeriesSamples(samples: List<FloatArray>) {
        samples.forEach { values ->
            values.forEachIndexed { index, value -> addValue(index, value) }
        }
        invalidate()
    }

    fun clear() {
        series.forEach { it.clear() }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        for (i in 1 until 4) {
            val y = h * i / 4f
            canvas.drawLine(0f, y, w, y, gridPaint)
        }

        if (zeroCentered && minValue < 0f && maxValue > 0f) {
            val zeroY = valueToY(0f, h)
            canvas.drawLine(0f, zeroY, w, zeroY, axisPaint)
        }

        series.forEachIndexed { index, values ->
            if (index >= lineColors.size || values.size < 2) return@forEachIndexed
            linePaint.color = lineColors[index]
            val stepX = w / (capacity().coerceAtLeast(2) - 1)
            var previousX = 0f
            var previousY = valueToY(values.first(), h)
            values.forEachIndexed { sampleIndex, value ->
                if (sampleIndex == 0) return@forEachIndexed
                val x = sampleIndex * stepX
                val y = valueToY(value, h)
                canvas.drawLine(previousX, previousY, x, y, linePaint)
                previousX = x
                previousY = y
            }
        }
    }

    private fun addValue(index: Int, value: Float) {
        if (index !in series.indices) return
        val target = series[index]
        target.addLast(value.coerceIn(minValue, maxValue))
        while (target.size > capacity()) {
            target.removeFirst()
        }
    }

    private fun valueToY(value: Float, height: Float): Float {
        val normalized = (value - minValue) / (maxValue - minValue)
        return height - normalized.coerceIn(0f, 1f) * height
    }

    private fun capacity(): Int = (width / 2).coerceAtLeast(120)
}
