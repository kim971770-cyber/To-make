package com.phoneeye.app.core

/** What stays in the owner's own hands. */
object Guard {
    private val moneyApps = listOf(
        "bank", "wallet", "com.kbstar", "com.shinhan", "com.wooricard", "com.hanaskcard", "com.hanacard", "com.lcacapp",
        "com.hyundaicard", "kr.co.samsungcard", "com.lottecard", "com.bccard", "com.kbcard", "nh.smart", "com.nonghyup",
        "com.ibk", "com.epost.psf", "viva.republica.toss", "com.kakaopay", "com.nhnent.payapp", "com.samsung.android.spay",
        "com.paypal", "com.smg.spbs", "com.truefriend", "com.kiwoom", "com.miraeasset", "com.dunamu", "com.btckorea", "com.authy",
        "com.google.android.apps.authenticator",
    )
    private val consentApps = listOf("permissioncontroller", "packageinstaller")
    private const val STORE = "com.android.vending"
    const val UNKNOWN = "어떤 앱이 앞에 있는지 확인하지 못해 멈췄습니다. 앱이 켜지는 중일 수 있으니 잠시 뒤 다시 하세요. 계속 그러면 안드로이드가 내용을 숨기는 창(권한 허용 등)이니 사용자가 직접 눌러야 합니다."
    const val SELF = "com.phoneeye.app"
    private const val SWITCH = "맡기려면 사용자가 Phone Eye 앱에서 '설치·권한·비밀번호도 맡기기'를 켜야 합니다."

    private val pay = Regex(
        "(구매|결제|주문|송금|이체)(?!\\s*(내역|목록|이력|후기|조회|기록|수단|방법|배송))|(?i)\\b(buy|purchase|pay|checkout|place order|subscribe)\\b(?!\\s*history)",
    )
    /** Topping up money or game currency; "충전" alone is also what a battery does. */
    private val topUp = Regex("^\\s*충전\\s*$|충전\\s*(하기|금액)|(캐시|포인트|머니|페이|코인|골드|다이아|다이아몬드|보석|젬|루비|크리스탈|잔액|교통카드|\\d원)\\s*(을|를)?\\s*충전")
    private val storePay = Regex("[₩$€¥]\\s?\\d|\\d원|구독|(?i)subscribe|1-tap")

    /** An app that cannot be identified is treated like one that must not be shown. */
    fun hidden(pkg: String?) = pkg == null || moneyApps.any { pkg.contains(it, ignoreCase = true) }

    fun whyHidden(pkg: String?) = if (pkg == null) UNKNOWN else "금융·결제 앱이 앞에 있어 보여 드리지 않습니다. 사용자가 직접 해야 합니다."

    /** Stands for a gesture that aims at no button, such as scrolling. */
    const val NO_BUTTON = "-"

    /** Null when touching is fine. [label] is what the target says, or null when nothing readable is there.
     *  [consent] is the owner's switch for permission and install dialogs. Payments stay refused either way. */
    fun refuse(pkg: String?, label: String?, consent: Boolean = false): String? = when {
        pkg == null -> UNKNOWN
        hidden(pkg) -> "금융·결제 앱은 다루지 않습니다. 사용자가 직접 해야 합니다."
        pkg == SELF -> "Phone Eye 앱 설정은 사용자가 직접 바꿔야 합니다."
        !consent && consentApps.any { it in pkg } -> "권한 허용이나 앱 설치 확인은 사용자가 직접 눌러야 합니다. $SWITCH"
        // Android hides consent buttons such as "Start recording" from accessibility on purpose.
        (pkg == STORE || pkg == "com.android.systemui" || consentApps.any { it in pkg }) && label == null -> "Play 스토어와 시스템 창에서는 무엇인지 읽을 수 없는 곳을 누르지 않습니다."
        label != null && (pay.containsMatchIn(label) || topUp.containsMatchIn(label) || pkg == STORE && storePay.containsMatchIn(label)) && label.length <= 60 ->
            "결제로 이어질 수 있는 버튼('$label')이라 누르지 않았습니다. 사용자가 직접 눌러야 합니다."
        else -> null
    }

    /** The store asks for a password to confirm a purchase, so that one is never typed. */
    fun refusePassword(pkg: String?, consent: Boolean): String? = when {
        pkg == STORE -> "Play 스토어의 비밀번호는 결제 확인일 수 있어 사용자가 직접 입력해야 합니다."
        !consent -> "비밀번호 칸은 사용자가 직접 입력해야 합니다. $SWITCH"
        else -> null
    }
}
