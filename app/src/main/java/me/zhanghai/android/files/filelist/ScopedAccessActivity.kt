package me.zhanghai.android.files.filelist

import android.app.Activity
import android.os.Bundle

/** Android has rejected this deprecated storage request since Android 10. */
class ScopedAccessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        finish()
    }
}
