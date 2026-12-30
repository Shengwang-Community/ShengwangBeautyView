package cn.shengwang.videobeauty

import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.util.Log
import android.view.TextureView
import android.view.View
import android.widget.Toast
import cn.shengwang.beauty.core.ShengwangBeautyManager
import cn.shengwang.beauty.ui.model.BeautyModule
import io.agora.rtc2.Constants
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.RtcEngineConfig
import io.agora.rtc2.RtcEngineEx
import cn.shengwang.videobeauty.databinding.ActivityBeautyExampleBinding
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.video.VideoCanvas
import io.agora.rtc2.video.VideoEncoderConfiguration
import io.agora.rtc2.IMediaExtensionObserver
import io.agora.rtc2.ExtensionContext
import org.json.JSONObject

/**
 * 美颜功能使用示例 Activity
 * 使用本地美颜资源，资源已在 BeautyMainActivity 中加载
 */
class BeautyExampleActivity : BaseActivity<ActivityBeautyExampleBinding>() {

    private val TAG = "BeautyExampleActivity"

    private var isInitialized = false
    private var rtcEngine: RtcEngineEx? = null
    var isFrontCamera = true

    private var channelName: String? = null
    private var materialPath: String? = null
    private var uid: Int = 0 // RTC 用户 ID
    private var yuvSource: YuvFileVideoSource? = null

    companion object {
        const val EXTRA_CHANNEL_NAME = "channel_name"
        const val EXTRA_MATERIAL_PATH = "material_path"

        private const val BEAUTY_PROVIDER_NAME = "agora_video_filters_clear_vision"
        private const val BEAUTY_EXTENSION_NAME = "clear_vision"
        private const val FD_EVENT_KEY = "FDInfo"
    }

    override fun getViewBinding(): ActivityBeautyExampleBinding = ActivityBeautyExampleBinding.inflate(layoutInflater)

    override fun initView() {

        val binding = mBinding ?: return

        // 获取频道号和美颜资源路径
        channelName = intent.getStringExtra(EXTRA_CHANNEL_NAME)
        materialPath = intent.getStringExtra(EXTRA_MATERIAL_PATH)
        
        if (channelName.isNullOrEmpty()) {
            Log.w(TAG, "Channel name is empty, finishing activity")
            finish()
            return
        }
        
        if (materialPath.isNullOrEmpty()) {
            Log.e(TAG, "Material path is empty, finishing activity")
            finish()
            return
        }
        
        Log.d(TAG, "Channel name: $channelName")
        Log.d(TAG, "Material path: $materialPath")

        // 设置返回按钮点击事件
        binding.ivBack.setOnClickListener {
            finish()
        }

        // 点击视频区域隐藏美颜面板
        binding.flVideoContainer.setOnClickListener {
            if (binding.beautyControlView.visibility == View.VISIBLE) {
                binding.beautyControlView.visibility = View.GONE
            }
        }

        // 设置美颜按钮点击事件 - 直接显示/隐藏 View
        binding.tvBeauty.setOnClickListener {
            val beautyView = binding.beautyControlView
            beautyView.visibility = if (beautyView.visibility == View.VISIBLE) {
                View.GONE
            } else {
                View.VISIBLE
            }
        }

        // 设置切换摄像头按钮点击事件
        binding.tvSwitchCamera.setOnClickListener {
            if (isInitialized) {
                isFrontCamera = !isFrontCamera
                rtcEngine?.switchCamera()
            }
        }

        binding.tvSaveBeauty.setOnClickListener {
            if (isInitialized) {
                binding.beautyControlView.saveBeauty(BeautyModule.BEAUTY)
                binding.beautyControlView.saveBeauty(BeautyModule.STYLE_MAKEUP)
                binding.beautyControlView.saveBeauty(BeautyModule.FILTER)
                showToast(getString(R.string.beauty_setting_saved_info))
            }
        }

        binding.tvResetBeauty.setOnClickListener {
            if (isInitialized) {
                binding.beautyControlView.resetBeauty(BeautyModule.BEAUTY)
                binding.beautyControlView.resetBeauty(BeautyModule.STYLE_MAKEUP)
                binding.beautyControlView.resetBeauty(BeautyModule.FILTER)
                showToast(getString(R.string.beauty_setting_reseted_info))
            }
        }

        initializeBeauty()
        joinChannel()
    }

    private fun initializeBeauty() {
        if (isInitialized) return
        isInitialized = true

        rtcEngine = createRtcEngine()

        val yuvUri = intent.getStringExtra(BeautyMainActivity.EXTRA_YUV_URI)?.let(Uri::parse)
        if (yuvUri != null) {
            val width = intent.getIntExtra(BeautyMainActivity.EXTRA_YUV_WIDTH, 0)
            val height = intent.getIntExtra(BeautyMainActivity.EXTRA_YUV_HEIGHT, 0)
            val fps = intent.getIntExtra(BeautyMainActivity.EXTRA_YUV_FPS, 0)
            val format = intent.getStringExtra(BeautyMainActivity.EXTRA_YUV_FORMAT)
                ?.let { runCatching { YuvFormat.valueOf(it) }.getOrNull() }
            if (width > 0 && height > 0 && fps in 1..60 && format != null) {
                val result = rtcEngine?.setExternalVideoSource(
                    true,
                    false,
                    Constants.ExternalVideoSourceType.VIDEO_FRAME
                )
                Log.d(TAG, "Enabled custom YUV video source, result=$result")
                if (result == Constants.ERR_OK) {
                    yuvSource = YuvFileVideoSource(
                        contentResolver,
                        rtcEngine!!,
                        YuvSourceConfig(yuvUri, width, height, fps, format)
                    )
                    mBinding?.tvSwitchCamera?.isEnabled = false
                    Log.d(TAG, "Using external YUV source: ${width}x${height} ${fps}fps ${format.label}")
                } else {
                    Log.e(TAG, "Unable to enable custom YUV source, errorCode=$result")
                    rtcEngine?.setExternalVideoSource(
                        false,
                        false,
                        Constants.ExternalVideoSourceType.VIDEO_FRAME
                    )
                }
            } else {
                Log.e(TAG, "Invalid YUV source configuration; falling back to camera")
            }
        }
        val path = materialPath ?: run {
            Log.e(TAG, "Material path is null, cannot initialize beauty SDK")
            return
        }

        Log.d(TAG, "Initializing beauty manager with material path: $path")

        // 初始化美颜 SDK
        val useV2 = intent.getBooleanExtra(BeautyMainActivity.EXTRA_USE_V2, true)
        val enableFaceAuthenticity = intent.getBooleanExtra(
            BeautyMainActivity.EXTRA_ENABLE_FACE_AUTHENTICITY, true
        )
        val showLandmark = intent.getBooleanExtra(BeautyMainActivity.EXTRA_SHOW_LANDMARK, false)
        val sourceType = if (yuvSource != null) {
            Constants.MediaSourceType.CUSTOM_VIDEO_SOURCE
        } else {
            Constants.MediaSourceType.PRIMARY_CAMERA_SOURCE
        }
        val success = ShengwangBeautyManager.initBeautySDK(
            path,
            rtcEngine!!,
            useV2Detector = useV2,
            enableFaceAuthenticity = enableFaceAuthenticity,
            showLandmark = showLandmark,
            sourceType = sourceType
        )
        if (success) {
            // 初始化成功后，默认开启美颜
            ShengwangBeautyManager.enable(true)
            Log.d(TAG, "Beauty manager initialized successfully")
        } else {
            Log.e(TAG, "Failed to initialize beauty manager")
        }
    }

    private fun createRtcEngine(): RtcEngineEx {
        val config = RtcEngineConfig()
        config.mContext = App.instance()
        config.mAppId = BuildConfig.App_ID
        config.mEventHandler = object : IRtcEngineEventHandler() {
            override fun onError(err: Int) {
                super.onError(err)
                Log.d(TAG, "Rtc Error code err: $err, msg:" + RtcEngine.getErrorDescription(err))
            }

            override fun onJoinChannelSuccess(channel: String?, uid: Int, elapsed: Int) {
                super.onJoinChannelSuccess(channel, uid, elapsed)
                Log.d(TAG, "onJoinChannelSuccess channel: $channel, uid: $uid")
            }

            override fun onLeaveChannel(stats: RtcStats?) {
                super.onLeaveChannel(stats)
                Log.d(TAG, "onLeaveChannel")
            }
        }
        config.mExtensionObserver = object : IMediaExtensionObserver {
            override fun onEventWithContext(extContext: ExtensionContext, key: String?, value: String?) {
                // 处理fd event
                if (extContext.providerName != BEAUTY_PROVIDER_NAME ||
                    extContext.extensionName != BEAUTY_EXTENSION_NAME ||
                    value.isNullOrEmpty()
                ) {
                    return
                }
                if (key == FD_EVENT_KEY) {
                    handleFaceDetectionEvent(value)
                }
            }
        }
        return (RtcEngine.create(config) as RtcEngineEx).apply {
            enableVideo()
        }
    }

    /**
     * 解析人脸检测信息 (FD event)
     */
    private fun handleFaceDetectionEvent(value: String) {
        try {
            val json = JSONObject(value)
            val status = json.optInt("status", 0)
            val faceInfos = mutableListOf<Pair<Double, String>>()
            var index = 0
            while (json.has("fd_score$index") && json.has("fd_box$index")) {
                val score = json.optDouble("fd_score$index", 0.0)
                val box = json.optString("fd_box$index", "")
                faceInfos.add(score to box)
                index++
            }
            Log.d(TAG, "[BeautySDK] FD status: $status, detected ${faceInfos.size} face(s)")
            faceInfos.forEachIndexed { i, info ->
                Log.d(TAG, "[BeautySDK]   face$i: score=${info.first}, box=${info.second}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse FD event: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        // 如果已初始化，则开始预览并加入频道
        if (isInitialized && rtcEngine != null) {
            val source = if (yuvSource != null) {
                Constants.VideoSourceType.VIDEO_SOURCE_CUSTOM
            } else {
                Constants.VideoSourceType.VIDEO_SOURCE_CAMERA_PRIMARY
            }
            rtcEngine?.startPreview(source)
        }
    }

    /**
     * 加入 RTC 频道
     */
    private fun joinChannel() {
        val name = channelName ?: return
        val usingExternalSource = yuvSource != null
        val options = ChannelMediaOptions().apply {
            clientRoleType = Constants.CLIENT_ROLE_BROADCASTER
            autoSubscribeAudio = true
            publishMicrophoneTrack = true
            publishCameraTrack = !usingExternalSource
            publishCustomVideoTrack = usingExternalSource
        }
        val result = rtcEngine?.joinChannel(null, name, uid, options) ?: -1
        if (result == Constants.ERR_OK) {
            Log.d("BeautyExampleActivity", "Join channel success: $name, uid: $uid")
        } else {
            Log.e("BeautyExampleActivity", "Join channel failed: ${RtcEngine.getErrorDescription(result)}")
        }

        val videoView = TextureView(this).apply {
            mBinding?.flVideoContainer?.addView(this)
        }
        val canvas = VideoCanvas(videoView, Constants.RENDER_MODE_HIDDEN, 0).apply {
            if (usingExternalSource) {
                sourceType = Constants.VideoSourceType.VIDEO_SOURCE_CUSTOM.value
            }
        }
        rtcEngine?.setupLocalVideo(canvas)

        val encoderConfig = VideoEncoderConfiguration().apply {
            dimensions = VideoEncoderConfiguration.VD_1280x720
            frameRate = 24
        }
        rtcEngine?.setVideoEncoderConfiguration(encoderConfig)
        val source = if (usingExternalSource) {
            Constants.VideoSourceType.VIDEO_SOURCE_CUSTOM
        } else {
            Constants.VideoSourceType.VIDEO_SOURCE_CAMERA_PRIMARY
        }
        rtcEngine?.startPreview(source)
        yuvSource?.start()
    }


    private fun showToast(message: String) {
        val toast = Toast.makeText(this, message, Toast.LENGTH_SHORT)
        toast.show()
        Handler(Looper.getMainLooper()).postDelayed({ toast.cancel() }, 500)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isInitialized && rtcEngine != null) {
            isInitialized = false
            val wasUsingExternalSource = yuvSource != null
            yuvSource?.stop()
            yuvSource = null
            // 销毁美颜 SDK
            ShengwangBeautyManager.unInitBeautySDK()
            rtcEngine?.setExternalVideoSource(
                false,
                false,
                Constants.ExternalVideoSourceType.VIDEO_FRAME
            )
            if (wasUsingExternalSource) {
                rtcEngine?.stopPreview(Constants.VideoSourceType.VIDEO_SOURCE_CUSTOM)
            } else {
                rtcEngine?.stopPreview()
            }
            rtcEngine?.leaveChannel()
            
            rtcEngine = null
            RtcEngine.destroy()
        }
    }
}
