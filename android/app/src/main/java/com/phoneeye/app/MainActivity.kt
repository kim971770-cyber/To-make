package com.phoneeye.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.phoneeye.app.core.Notes

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var state: TextView
    private lateinit var power: Switch
    private lateinit var consent: Switch
    private lateinit var relay: EditText
    private lateinit var access: TextView
    private lateinit var accessButton: Button
    private lateinit var screen: TextView
    private lateinit var screenButton: Button
    private lateinit var url: TextView
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { refresh(); main.postDelayed(this, 700) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        actionBar?.hide()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(col) }
        scroll.setOnApplyWindowInsetsListener { _, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            col.setPadding(b.left + dp(24), b.top + dp(24), b.right + dp(24), b.bottom + dp(24))
            WindowInsets.CONSUMED
        }

        col.add(text("Phone Eye ${packageManager.getPackageInfo(packageName, 0).versionName}", 26f, true))
        state = col.add(text("", 16f))
        power = col.add(Switch(this).apply {
            text = "Claude와 연결"; textSize = 18f; minHeight = dp(56)
            setOnClickListener { turn(isChecked) }
        })

        col.add(heading("1. 중계 서버 주소"))
        col.add(text("Cloudflare에 올린 뒤 받은 workers.dev 주소를 넣으세요.", 14f))
        relay = col.add(EditText(this).apply {
            hint = "https://phone-eye-relay.내이름.workers.dev"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.relay)
        })
        col.add(button("주소 저장") { saveRelay() })

        col.add(heading("2. 접근성 권한"))
        access = col.add(text("", 14f))
        accessButton = col.add(button("접근성 설정 열기") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })

        col.add(heading("3. 화면 녹화"))
        screen = col.add(text("", 14f))
        screenButton = col.add(button("") { toggleScreen() })

        col.add(heading("4. Claude에 넣을 주소"))
        col.add(text("브라우저로 claude.ai에 들어가 커넥터 → 커스텀 커넥터 추가에 붙여 넣으세요. 이 주소를 아는 사람은 이 기기를 조작할 수 있으니 남에게 보내지 마세요.", 14f))
        url = col.add(text("", 14f))
        col.add(button("주소 복사") { copy() })
        col.add(button("주소 새로 만들기") { renew() })

        col.add(heading("5. 맡길 일"))
        consent = col.add(Switch(this).apply {
            text = "설치·권한·비밀번호도 맡기기"; textSize = 16f; minHeight = dp(56)
            setOnClickListener { allow(isChecked) }
        })
        col.add(text("끄면 앱 설치 확인, 권한 허용 창, 비밀번호 칸을 Claude가 건드리지 않습니다. 결제와 금융 앱은 켜도 막습니다. 안드로이드가 내용을 숨기는 권한 창은 켜도 직접 눌러야 합니다.", 14f))

        col.add(heading("6. 오답노트"))
        col.add(text("Claude가 앱마다 잘못한 일과 다음에 할 일을 적어 둔 것입니다. 이 기기에만 저장되고, 적힌 대로 저절로 움직이지는 않습니다.", 14f))
        col.add(button("오답노트 보기") { showNotes() })
        setContentView(scroll)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    }

    override fun onResume() { super.onResume(); tick.run() }
    override fun onPause() { main.removeCallbacks(tick); super.onPause() }

    private fun refresh() {
        val granted = EyeService.now != null
        val recording = ScreenService.now != null
        state.text = when {
            !prefs.on -> "연결 꺼짐"
            !granted -> "접근성 권한을 켜야 연결됩니다"
            else -> "서버: ${Link.state}"
        }
        power.isChecked = prefs.on
        consent.isChecked = prefs.consent
        access.text = if (granted) "켜져 있습니다." else "설정에서 Phone Eye를 켜세요. '제한된 설정'이라고 막히면 설정 → 앱 → Phone Eye → 오른쪽 위 ⋮ → '제한된 설정 허용'을 먼저 누르세요."
        accessButton.visibility = if (granted) View.GONE else View.VISIBLE
        screen.text = if (recording) "켜져 있습니다. 최근 30초만 메모리에 두고 저장하지 않습니다." else "꺼져 있습니다. 게임과 '방금 장면 다시 보기'에 필요합니다. 폰을 재시작하거나 화면을 잠그면 다시 켜야 할 수 있습니다."
        screenButton.text = if (recording) "화면 녹화 끄기" else "화면 녹화 시작"
        url.text = if (prefs.relay.isEmpty()) "먼저 1번에서 주소를 저장하세요." else prefs.relay + "/mcp/••••••" + prefs.claudeUrl.takeLast(4)
    }

    private fun turn(on: Boolean) {
        if (on && prefs.relay.isEmpty() && !saveRelay()) { refresh(); return }
        prefs.on = on
        EyeService.now?.connectionChanged()
        refresh()
    }

    private fun allow(on: Boolean) {
        if (!on) { prefs.consent = false; return }
        consent.isChecked = false
        AlertDialog.Builder(this).setTitle("설치·권한·비밀번호도 맡길까요?")
            .setMessage("Claude가 앱을 설치하고, 앱에 권한을 주고, 비밀번호 칸을 채울 수 있게 됩니다. Claude에 넣은 주소가 새어 나가면 그 사람도 똑같이 할 수 있습니다. 채팅에 쓴 비밀번호는 대화 기록에 남습니다.")
            .setPositiveButton("맡기기") { _, _ -> prefs.consent = true; refresh() }
            .setNegativeButton("취소", null).show()
    }

    private fun saveRelay(): Boolean {
        val clean = Prefs.cleanRelay(relay.text.toString())
        if (clean == null) { toast("https:// 로 시작하는 주소를 넣으세요."); return false }
        prefs.relay = clean
        relay.setText(clean)
        EyeService.now?.connectionChanged()
        toast("저장했습니다.")
        refresh()
        return true
    }

    private fun toggleScreen() {
        if (ScreenService.now != null) { stopService(Intent(this, ScreenService::class.java)); return }
        val m = getSystemService(MediaProjectionManager::class.java)
        val ask = if (Build.VERSION.SDK_INT >= 34) m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else m.createScreenCaptureIntent()
        @Suppress("DEPRECATION") startActivityForResult(ask, 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 1 && resultCode == RESULT_OK && data != null)
            startForegroundService(Intent(this, ScreenService::class.java).setAction(ScreenService.START).putExtra(ScreenService.DATA, data))
    }

    private fun copy() {
        if (prefs.relay.isEmpty()) return toast("먼저 1번에서 주소를 저장하세요.")
        val clip = ClipData.newPlainText("Phone Eye", prefs.claudeUrl)
        clip.description.extras = PersistableBundle().apply { putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        toast("복사했습니다.")
    }

    private fun renew() {
        AlertDialog.Builder(this).setTitle("주소를 새로 만들까요?")
            .setMessage("지금 주소는 바로 못 쓰게 되고, Claude 커넥터에 새 주소를 다시 넣어야 합니다.")
            .setPositiveButton("새로 만들기") { _, _ -> prefs.newKey(); EyeService.now?.connectionChanged(); refresh() }
            .setNegativeButton("취소", null).show()
    }

    private fun showNotes() {
        val notes = Notes({ prefs.notes }, { prefs.notes = it })
        val body = notes.apps().joinToString("\n\n") { app ->
            val name = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(app, 0)).toString() }.getOrDefault(app)
            name + notes.of(app).joinToString("") { "\n$it" }
        }
        val box = AlertDialog.Builder(this).setTitle("오답노트").setMessage(body.ifEmpty { "아직 적은 것이 없습니다." }).setPositiveButton("닫기", null)
        if (body.isNotEmpty()) box.setNegativeButton("모두 지우기") { _, _ -> notes.clear(); toast("지웠습니다.") }
        box.show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private val ink by lazy { obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary)).run { getColorStateList(0).also { recycle() } } }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun text(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        // The device's own default is too faint to read on some dark themes.
        setTextColor(ink)
        text = s; textSize = size; setPadding(0, dp(4), 0, dp(4)); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun heading(s: String) = text(s, 18f, true).apply { setPadding(0, dp(28), 0, dp(4)); isAccessibilityHeading = true }
    private fun button(s: String, click: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; setOnClickListener { click() } }
    private fun <T : View> LinearLayout.add(v: T): T { addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)); return v }
}
