package cn.lockscreen.hurry

import android.app.Application
import cn.lockscreen.hurry.data.SecurityStore

/** 应用级存储只有一个实例，避免多个 DataStore 同时操作同一文件。 */
class HurryApplication : Application() {
    val securityStore by lazy { SecurityStore(this) }
}
