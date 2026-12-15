package github.daisukikaffuchino.rebootnya.shizuku

import android.content.Context
import android.os.RemoteException
import android.util.Log
import androidx.annotation.Keep
import github.daisukikaffuchino.rebootnya.IShellService
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference


class NyaShellService : IShellService.Stub {
    constructor() {
        Log.i("UserService", "constructor")
    }

    @Keep
    constructor(context: Context) {
        Log.i("UserService", "constructor with Context: context=$context")
    }

    @Throws(RemoteException::class)
    override fun exec(cmd: String): Int {
        return executeCommandWithTimeout(cmd, 3000)
    }

    fun executeCommandWithTimeout(cmd: String, timeoutMs: Long): Int {
        val executor = Executors.newSingleThreadExecutor()
        val processRef = AtomicReference<Process?>()
        val future = executor.submit(Callable {
            val devNull = File("/dev/null")
            val process = ProcessBuilder("sh", "-c", cmd)
                .redirectOutput(devNull)
                .redirectError(devNull)
                .start()
            processRef.set(process)
            process.waitFor()
        })

        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            Log.d("ShellService", "Timeout", e)
            processRef.get()?.destroyForcibly()
            future.cancel(true)
            -2 //超时
        } catch (e: Exception) {
            Log.d("ShellService", "Error", e)
            processRef.get()?.destroyForcibly()
            -1
        } finally {
            executor.shutdownNow()
        }
    }

}