package desk

import androidx.compose.material3.Text
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application

fun main(args: Array<String>) {
    Graph.init()
    application {
        Window(onCloseRequest = ::exitApplication, title = "SysAdmin Pro") { Text("SysAdmin Pro") }
    }
}
