package me.zhanghai.android.files.filelist

import android.os.Environment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java8.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PickerStateTest {
    @Test
    fun currentDirectoryIsAvailableBeforeLiveDataObserversStart() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val store = ViewModelStore()
            try {
                val model = ViewModelProvider(store, ViewModelProvider.NewInstanceFactory())[
                    FileListViewModel::class.java
                ]
                val path = Paths.get(Environment.getExternalStorageDirectory().path)
                model.resetTo(path)
                assertEquals(path, model.currentPath)
            } finally {
                store.clear()
            }
        }
    }
}
