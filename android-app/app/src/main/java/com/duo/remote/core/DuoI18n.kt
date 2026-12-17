package com.duo.remote.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class DuoLangOption(val code: String, val shortLabel: String, val nativeLabel: String)

val DUO_LANG_OPTIONS = listOf(
    DuoLangOption("auto", "AUTO", "Auto / Tự động"),
    DuoLangOption("vi", "VI", "Tiếng Việt"),
    DuoLangOption("en", "EN", "English"),
    DuoLangOption("zh", "ZH", "中文"),
    DuoLangOption("ja", "JA", "日本語"),
    DuoLangOption("ko", "KO", "한국어")
)

data class DuoAndroidStrings(
    val navConnect: String,
    val navDisplay: String,
    val navFiles: String,
    val navMusic: String,
    val updateBtn: String,
    val standby: String,
    val verifyFirst: String,
    val languageTitle: String,
    val syncAllDevices: String,
    val guideSkip: String,
    val guideBack: String,
    val guideNext: String,
    val guideStart: String,
    val guideKicker: String,
    val step1Tag: String,
    val step1Title: String,
    val step1Desc: String,
    val step1Badges: List<String>,
    val step2Tag: String,
    val step2Title: String,
    val step2Desc: String,
    val step2Badges: List<String>,
    val step3Tag: String,
    val step3Title: String,
    val step3Desc: String,
    val step3Badges: List<String>,
    val step4Tag: String,
    val step4Title: String,
    val step4Desc: String,
    val step4Badges: List<String>,
    val controlPc: String,
    val disconnect: String,
    val usbDirectConnect: String,
    val shareAndroidToPc: String,
    val stop: String,
    val sendFilesToWin: String,
    val selectFilesToSend: String,
    val transferActivity: String,
    val noTransfersYet: String,
    val liveAudioBridge: String,
    val listenPcAudio: String,
    val stopPcAudio: String,
    val androidToPc: String,
    val stopSending: String,
    val selectTrack: String,
    val remoteTouchEnabled: String,
    val enableRemoteTouch: String,
    val netMeshActive: String,
    val netMeshOff: String,
    val netMeshWanPaused: String
)

private val EN_STRINGS = DuoAndroidStrings(
    navConnect = "Connect",
    navDisplay = "Display",
    navFiles = "Files",
    navMusic = "Music",
    updateBtn = "Update",
    standby = "Standby",
    verifyFirst = "Verify First",
    languageTitle = "Language (All Devices)",
    syncAllDevices = "Sync across all connected devices",
    guideSkip = "Skip",
    guideBack = "Back",
    guideNext = "Next",
    guideStart = "Get Started",
    guideKicker = "Quick Visual Guide",
    step1Tag = "STEP 01 · CONNECT",
    step1Title = "Pair Any Device in 1 Tap",
    step1Desc = "Connect over Wi-Fi LAN, USB 0ms, Direct P2P (no router), or worldwide via 9-digit Global ID.",
    step1Badges = listOf("Wi-Fi / USB 0ms", "Direct P2P", "Global ID"),
    step2Tag = "STEP 02 · CONTROL & DISPLAY",
    step2Title = "Control Both Ways & Extend Screens",
    step2Desc = "Supports Touch, Trackpad, USB/BT Mouse, D-Pad & 90° Rotation. Act as Extended Monitor #2, #3, #N.",
    step2Badges = listOf("Touch · Mouse · D-Pad", "Monitor #2..#N", "Rotate 90°"),
    step3Tag = "STEP 03 · HI-RES AUDIO & FILES",
    step3Title = "DSD / FLAC Sync & Instant Files",
    step3Desc = "Auto pre-caches Hi-Res DSD & lossless tracks locally for zero-stutter multi-room audio & unlimited file transfer.",
    step3Badges = listOf("DSD64–512 · FLAC", "Pre-Cache Sync", "Fast Files"),
    step4Tag = "STEP 04 · NETWORK BONDING",
    step4Title = "Pool Hardware Network Speed",
    step4Desc = "Share Wi-Fi + 5G/LTE bandwidth across local devices to boost Primary (auto-off on Online WAN).",
    step4Badges = listOf("Wi-Fi + 5G Mesh", "Boost Primary", "Off on WAN"),
    controlPc = "Control PC",
    disconnect = "Disconnect",
    usbDirectConnect = "USB Direct Connect (0ms Mode)",
    shareAndroidToPc = "Share Android → PC",
    stop = "Stop",
    sendFilesToWin = "Send Files to Windows",
    selectFilesToSend = "Select Files to Send",
    transferActivity = "Transfer Activity",
    noTransfersYet = "No transfers yet",
    liveAudioBridge = "Live System Audio Bridge",
    listenPcAudio = "Listen PC Audio",
    stopPcAudio = "Stop PC Audio",
    androidToPc = "Android → PC",
    stopSending = "Stop Sending",
    selectTrack = "Select a Track to Stream",
    remoteTouchEnabled = "Remote Touch Enabled",
    enableRemoteTouch = "Enable Remote Touch",
    netMeshActive = "Network Bonding Active",
    netMeshOff = "Network Hardware Sharing Off",
    netMeshWanPaused = "Network Mesh (Paused on Online WAN)"
)

private val VI_STRINGS = DuoAndroidStrings(
    navConnect = "Kết nối",
    navDisplay = "Màn hình",
    navFiles = "Tệp tin",
    navMusic = "Âm nhạc",
    updateBtn = "Cập nhật",
    standby = "Chờ kết nối",
    verifyFirst = "Xác thực",
    languageTitle = "Ngôn ngữ (Toàn bộ thiết bị)",
    syncAllDevices = "Tự động đổi ngôn ngữ trên tất cả máy đang kết nối",
    guideSkip = "Bỏ qua",
    guideBack = "Quay lại",
    guideNext = "Tiếp tục",
    guideStart = "Bắt đầu ngay",
    guideKicker = "Hướng dẫn sử dụng nhanh",
    step1Tag = "BƯỚC 01 · KẾT NỐI",
    step1Title = "Ghép nối 1 chạm mọi thiết bị",
    step1Desc = "Kết nối qua Wi-Fi LAN, USB 0ms, Direct P2P (không cần router) hoặc toàn cầu bằng ID 9 số.",
    step1Badges = listOf("Wi-Fi / USB 0ms", "Direct P2P", "ID 9 số"),
    step2Tag = "BƯỚC 02 · ĐIỀU KHIỂN & MÀN HÌNH",
    step2Title = "Điều khiển 2 chiều & Mở rộng màn hình",
    step2Desc = "Hỗ trợ Cảm ứng, Chuột rời, D-Pad & Xoay 90°. Làm Màn hình phụ #2, #3, #N cho máy tính.",
    step2Badges = listOf("Cảm ứng · Chuột · D-Pad", "Màn hình #2..#N", "Xoay 90°"),
    step3Tag = "BƯỚC 03 · NHẠC HI-RES & GỬI FILE",
    step3Title = "Nhạc DSD/FLAC đồng bộ & Gửi tệp nhanh",
    step3Desc = "Tự tải trước (Pre-Cache) nhạc DSD/Lossless về máy để phát đồng bộ mượt tuyệt đối & truyền file tốc độ cao.",
    step3Badges = listOf("DSD64–512 · FLAC", "Pre-Cache 100%", "Gửi tệp tức thì"),
    step4Tag = "BƯỚC 04 · CỘNG GỘP MẠNG",
    step4Title = "Gộp băng thông Wi-Fi + 5G đa thiết bị",
    step4Desc = "Chia sẻ phần cứng mạng giữa các máy cục bộ để tăng tốc máy Chính (tự tắt khi Remote Online WAN).",
    step4Badges = listOf("Gộp Wi-Fi + 5G", "Tăng tốc máy chính", "Tắt trên WAN"),
    controlPc = "Điều khiển PC",
    disconnect = "Ngắt kết nối",
    usbDirectConnect = "Kết nối USB trực tiếp (0ms)",
    shareAndroidToPc = "Chiếu Android → PC",
    stop = "Dừng",
    sendFilesToWin = "Gửi tệp sang Windows",
    selectFilesToSend = "Chọn tệp để gửi",
    transferActivity = "Lịch sử truyền tệp",
    noTransfersYet = "Chưa có tệp nào",
    liveAudioBridge = "Cầu âm thanh hệ thống trực tiếp",
    listenPcAudio = "Nghe âm thanh PC",
    stopPcAudio = "Dừng âm thanh PC",
    androidToPc = "Android → PC",
    stopSending = "Dừng gửi",
    selectTrack = "Chọn bài nhạc để phát",
    remoteTouchEnabled = "Điều khiển cảm ứng đã bật",
    enableRemoteTouch = "Bật điều khiển cảm ứng",
    netMeshActive = "Đang gộp mạng phần cứng",
    netMeshOff = "Chia sẻ mạng đang tắt",
    netMeshWanPaused = "Gộp mạng tạm tắt trên WAN Online"
)

private val ZH_STRINGS = EN_STRINGS.copy(
    navConnect = "连接", navDisplay = "屏幕", navFiles = "文件", navMusic = "音乐",
    updateBtn = "更新", standby = "待机", verifyFirst = "首次验证",
    languageTitle = "语言（同步全部设备）", syncAllDevices = "自动同步所有已连接设备的语言",
    guideSkip = "跳过", guideBack = "上一步", guideNext = "下一步", guideStart = "开始使用",
    guideKicker = "快速视觉指南",
    step1Tag = "步骤 01 · 连接", step1Title = "一键连接任意设备",
    step1Desc = "支持局域网、USB 0ms、无需路由器的 Wi-Fi 直连或 9 位全球 ID。",
    step2Tag = "步骤 02 · 控屏与扩展", step2Title = "双向控制与扩展屏 #2..#N",
    step2Desc = "支持触控、外接鼠标、遥控方向键及 90° 旋转。",
    step3Tag = "步骤 03 · Hi-Res 音频与文件", step3Title = "DSD/FLAC 多房同步与文件互传",
    step3Desc = "预先本地缓存高解析音频实现零卡顿同步播放。",
    step4Tag = "步骤 04 · 网络聚合", step4Title = "聚合 Wi-Fi + 5G 网速",
    step4Desc = "副屏设备共享带宽加速主设备（在线广域网自动关闭）。",
    controlPc = "控制电脑", disconnect = "断开", usbDirectConnect = "USB 直连 (0ms)",
    shareAndroidToPc = "投屏到电脑", stop = "停止", sendFilesToWin = "发送文件到 Windows",
    selectFilesToSend = "选择文件", transferActivity = "传输记录", noTransfersYet = "暂无传输记录",
    liveAudioBridge = "实时系统音频桥接", listenPcAudio = "收听电脑声音", stopPcAudio = "停止收听"
)

private val JA_STRINGS = EN_STRINGS.copy(
    navConnect = "接続", navDisplay = "画面", navFiles = "ファイル", navMusic = "音楽",
    updateBtn = "更新", standby = "待機中", verifyFirst = "初回認証",
    languageTitle = "言語（全デバイス同期）", syncAllDevices = "接続中の全デバイスの言語を同期",
    guideSkip = "スキップ", guideBack = "戻る", guideNext = "次へ", guideStart = "はじめる",
    guideKicker = "クイックガイド",
    step1Tag = "STEP 01 · 接続", step1Title = "ワンタップで接続",
    step1Desc = "LAN、USB 0ms、Direct P2P、9桁グローバルIDに対応。",
    step2Tag = "STEP 02 · 操作と拡張", step2Title = "双方向操作と拡張画面 #2〜#N",
    step2Desc = "タッチ・マウス・D-Pad・90°回転対応。",
    step3Tag = "STEP 03 · ハイレゾ音楽", step3Title = "DSD/FLAC同期＆高速転送",
    step3Desc = "事前キャッシュで途切れゼロのマルチ再生。",
    step4Tag = "STEP 04 · 通信統合", step4Title = "Wi-Fi + 5G 速度統合",
    step4Desc = "複数端末の回線を統合してメイン機を高速化。",
    controlPc = "PCを操作", disconnect = "切断", usbDirectConnect = "USB直結 (0ms)",
    shareAndroidToPc = "Android画面を共有", stop = "停止", sendFilesToWin = "Windowsへ送信",
    selectFilesToSend = "ファイルを選択", transferActivity = "転送履歴", noTransfersYet = "履歴なし",
    liveAudioBridge = "リアルタイム音声ブリッジ", listenPcAudio = "PC音声を聴く", stopPcAudio = "停止"
)

private val KO_STRINGS = EN_STRINGS.copy(
    navConnect = "연결", navDisplay = "화면", navFiles = "파일", navMusic = "음악",
    updateBtn = "업데이트", standby = "대기", verifyFirst = "최초 인증",
    languageTitle = "언어 (모든 기기 동기화)", syncAllDevices = "연결된 모든 기기 언어를 함께 변경",
    guideSkip = "건너뛰기", guideBack = "이전", guideNext = "다음", guideStart = "시작하기",
    guideKicker = "빠른 가이드",
    step1Tag = "STEP 01 · 연결", step1Title = "한 번의 탭으로 연결",
    step1Desc = "Wi-Fi LAN, USB 0ms, Direct P2P 및 9자리 글로벌 ID 지원.",
    step2Tag = "STEP 02 · 제어 및 확장", step2Title = "양방향 제어 및 확장 모니터",
    step2Desc = "터치, 마우스, D-Pad 및 90° 화면 회전 지원.",
    step3Tag = "STEP 03 · 하이레스 & 파일", step3Title = "DSD/FLAC 동기화 & 고속 전송",
    step3Desc = "사전 캐시로 끊김 없는 멀티룸 재생과 무제한 파일 전송.",
    step4Tag = "STEP 04 · 네트워크 결합", step4Title = "Wi-Fi + 5G 대역폭 통합",
    step4Desc = "보조 기기의 대역폭으로 메인 기기를 가속합니다.",
    controlPc = "PC 제어", disconnect = "연결 해제", usbDirectConnect = "USB 직결 (0ms)",
    shareAndroidToPc = "Android → PC 공유", stop = "중지", sendFilesToWin = "Windows로 파일 전송",
    selectFilesToSend = "파일 선택", transferActivity = "전송 기록", noTransfersYet = "전송 내역 없음",
    liveAudioBridge = "실시간 시스템 오디오 브리지", listenPcAudio = "PC 오디오 듣기", stopPcAudio = "중지"
)

class DuoPreferencesStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("duo_ui_prefs", Context.MODE_PRIVATE)

    private val _langPref = MutableStateFlow(prefs.getString("lang_pref", "auto") ?: "auto")
    val langPref: StateFlow<String> = _langPref.asStateFlow()

    private val _onboardingDone = MutableStateFlow(prefs.getBoolean("onboarding_done", false))
    val onboardingDone: StateFlow<Boolean> = _onboardingDone.asStateFlow()

    fun setLangPref(pref: String) {
        val clean = if (pref in listOf("auto", "vi", "en", "zh", "ja", "ko")) pref else "auto"
        prefs.edit().putString("lang_pref", clean).apply()
        _langPref.value = clean
    }

    fun markOnboardingDone() {
        prefs.edit().putBoolean("onboarding_done", true).apply()
        _onboardingDone.value = true
    }

    fun reopenOnboarding() {
        _onboardingDone.value = false
    }

    companion object {
        fun detectSystemLangCode(): String {
            val lang = Locale.getDefault().language.lowercase(Locale.ROOT)
            return when {
                lang.startsWith("vi") -> "vi"
                lang.startsWith("zh") -> "zh"
                lang.startsWith("ja") -> "ja"
                lang.startsWith("ko") -> "ko"
                else -> "en"
            }
        }

        fun resolveEffectiveCode(pref: String): String =
            if (pref == "auto") detectSystemLangCode() else pref

        fun stringsFor(pref: String): DuoAndroidStrings = when (resolveEffectiveCode(pref)) {
            "vi" -> VI_STRINGS
            "zh" -> ZH_STRINGS
            "ja" -> JA_STRINGS
            "ko" -> KO_STRINGS
            else -> EN_STRINGS
        }
    }
}
