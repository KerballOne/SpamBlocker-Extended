package spam.blocker.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Typeface
import android.os.ParcelFileDescriptor
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import spam.blocker.db.ContentRegexTable
import spam.blocker.db.HistoryRecord
import spam.blocker.db.NumberRegexTable
import spam.blocker.db.RegexRule
import spam.blocker.db.SmsTable
import spam.blocker.def.Def
import spam.blocker.util.Permission
import spam.blocker.util.spf

// Issue #7: apps such as Google Messages and Gmail post their notification text as a
//  SpannableString (formatted text), not a String. Notification Screening must still read it.
//
// End to end: this app posts a notification, the system delivers it to our
//  NotificationListenerService, and a Text Rule for the Body must match its text and log it
//  to history.
class NotificationScreeningTextTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    private val channelId = "notification_screening_text_test"
    private val listener = "${ctx.packageName}/${NotificationListenerService::class.java.name}"

    @Before
    fun setup() {
        val shell = InstrumentationRegistry.getInstrumentation().uiAutomation
        shell.grantRuntimePermission(ctx.packageName, Manifest.permission.POST_NOTIFICATIONS)
        // Read the output to wait for the command to finish.
        ParcelFileDescriptor.AutoCloseInputStream(
            shell.executeShellCommand("cmd notification allow_listener $listener")
        ).use { it.readBytes() }
        // The app caches permission state at startup and when Settings resumes;
        //  refresh it now that access was granted after the process started.
        Permission.init(ctx)

        spf.SharedPref(ctx).clear()
        NumberRegexTable().clearAll(ctx)
        ContentRegexTable().clearAll(ctx)
        SmsTable().clearAll(ctx)

        spf.Global(ctx).isNotificationScreeningEnabled = true
        spf.AppNotifications(ctx).setList(listOf(ctx.packageName))

        // A Text Rule for the notification Body that allows (so the notification is kept,
        //  and the screening is logged to history).
        ContentRegexTable().addNew(ctx, RegexRule().apply {
            pattern = ".*parcel.*"
            priority = 1
            isBlacklist = false
            flags = Def.FLAG_FOR_NOTIF_BODY
        })
        resetNotificationScreeningCache()

        nm.createNotificationChannel(
            NotificationChannel(channelId, "Test", NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.cancelAll()
    }

    @After
    fun teardown() {
        nm.cancelAll()
    }

    // Control: plain String text. Worked before the fix too.
    @Test
    fun plain_text_body_is_screened() {
        val body = "Your parcel is held, ref ${System.nanoTime()}"
        post(body)

        val record = awaitNotificationRecord()
        assertNotNull("no history record for a plain-text notification", record)
        assertEquals(body, record!!.extraInfo)
    }

    // Issue #7: formatted text, as Google Messages and Gmail post it.
    @Test
    fun spannable_text_body_is_screened() {
        val plain = "Your parcel is held, ref ${System.nanoTime()}"
        val body = SpannableString(plain).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        post(body)

        val record = awaitNotificationRecord()
        assertNotNull("no history record for a formatted-text notification", record)
        assertEquals(plain, record!!.extraInfo)
    }

    private fun post(body: CharSequence) {
        val n = Notification.Builder(ctx, channelId)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("Test Sender")
            .setContentText(body)
            .build()
        nm.notify(System.nanoTime().toInt(), n)
    }

    // The listener is called asynchronously by the system.
    private fun awaitNotificationRecord(timeoutMs: Long = 10_000): HistoryRecord? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            SmsTable().listRecords(ctx).firstOrNull { it.isFromNotification() }
                ?.let { return it }
            Thread.sleep(200)
        }
        return null
    }
}



