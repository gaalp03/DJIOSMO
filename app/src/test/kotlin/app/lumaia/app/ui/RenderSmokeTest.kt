package app.lumaia.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w914dp-h411dp-land-420dpi")
class RenderSmokeTest {
    @Test fun rendersCompose() {
        val act = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        act.setContent { Box(Modifier.fillMaxSize().background(Color.Red)) { Text("Hello Lumaia", color = Color.White) } }
        shadowOf(Looper.getMainLooper()).idle()
        val v = act.window.decorView
        println("decor ${v.width}x${v.height}")
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        val out = File(System.getProperty("lumaia.shots") ?: "build", "smoke.png").apply { parentFile?.mkdirs() }
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("pixel ${Integer.toHexString(bmp.getPixel(5, 5))} -> $out")
    }
}
