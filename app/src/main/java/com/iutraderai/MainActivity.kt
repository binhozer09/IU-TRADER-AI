package com.iutraderai

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private val captureRequest = 4102
    private lateinit var permissionStatus: TextView
    private var waitingForOverlayPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 36, 28, 36)
            setBackgroundColor(0xFF0B1220.toInt())
        }
        root.addView(TextView(this).apply {
            text = "IU TRADER AI"
            textSize = 28f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "ANÁLISE VISUAL ASSISTIDA  •  IQ OPTION"
            textSize = 12f
            setTextColor(0xFF67E8F9.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 28)
        })
        permissionStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFD1D5DB.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 22)
        }
        root.addView(permissionStatus)
        root.addView(actionButton("ABRIR JANELA FLUTUANTE") {
            if (!Settings.canDrawOverlays(this)) {
                waitingForOverlayPermission = true
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                startService(Intent(this, FloatingOverlayService::class.java))
            }
        }, buttonParams())
        root.addView(actionButton("INICIAR CAPTURA DA TELA") {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
        }, buttonParams())
        root.addView(actionButton("PARAR TUDO") {
            stopService(Intent(this, ScreenCaptureService::class.java))
            stopService(Intent(this, FloatingOverlayService::class.java))
            refreshPermissionStatus()
        }, buttonParams())
        root.addView(TextView(this).apply {
            text = "A captura depende da sua autorização do Android. O app não executa cliques nem operações. Enquanto a leitura do gráfico não for validada, o painel permanece em AGUARDANDO."
            textSize = 12f
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, 24, 0, 0)
        })
        setContentView(root)
        refreshPermissionStatus()
    }

    override fun onResume() {
        super.onResume()
        if (waitingForOverlayPermission) {
            waitingForOverlayPermission = false
            if (Settings.canDrawOverlays(this)) startService(Intent(this, FloatingOverlayService::class.java))
        }
        if (::permissionStatus.isInitialized) refreshPermissionStatus()
    }

    private fun refreshPermissionStatus() {
        val overlay = if (Settings.canDrawOverlays(this)) "Janela flutuante: autorizada" else "Janela flutuante: precisa de autorização"
        permissionStatus.text = overlay + "\nCaptura: solicitar ao iniciar cada sessão"
    }

    private fun actionButton(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun buttonParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = 12 }

    @Deprecated("Deprecated API retained for compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequest && resultCode == RESULT_OK && data != null) {
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
        }
    }
}
