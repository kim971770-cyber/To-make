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
    const val SELF = "com.phoneeye.app"

    private val pay = Regex(
        "(구매|결제|주문|송금|이체|충전)(?!\\s*(내역|목록|이력|후기|조회|기록|수단|방법|배송))|(?i)\\b(buy|purchase|pay|checkout|place order|subscribe)\\b(?!\\s*history)",
    )
    private val storePay = Regex("[₩$€¥]\\s?\\d|\\d원|구독|(?i)subscribe|1-tap")

    fun hidden(pkg: String?) = pkg != null && moneyApps.any { pkg.contains(it, ignoreCase = true) }

    /** Null when touching is fine. [label] is what the target says, or null when nothing readable is there. */
    fun refuse(pkg: String?, label: String?): String? = when {
        pkg == null -> null
        hidden(pkg) -> "금융·결제 앱은 다루지 않습니다. 사용자가 직접 해야 합니다."
        pkg == SELF -> "Phone Eye 앱 설정은 사용자가 직접 바꿔야 합니다."
        consentApps.any { it in pkg } -> "권한 허용이나 앱 설치 확인은 사용자가 직접 눌러야 합니다."
        pkg == STORE && label == null -> "Play 스토어에서는 무엇인지 읽을 수 없는 곳을 누르지 않습니다."
        label != null && (pay.containsMatchIn(label) || pkg == STORE && storePay.containsMatchIn(label)) && label.length <= 60 ->
            "결제로 이어질 수 있는 버튼('$label')이라 누르지 않았습니다. 사용자가 직접 눌러야 합니다."
        else -> null
    }
}
