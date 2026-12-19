package cn.raincheck.android

import android.app.job.JobScheduler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import cn.raincheck.android.data.DisclaimerConsent
import cn.raincheck.android.service.AndroidCredentialRenewalScheduler
import cn.raincheck.android.service.CredentialRenewalJobService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DisclaimerFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun onlyAgreementEnablesHomeAndBackgroundRefresh() {
        val app = compose.activity.application as RainCheckApp
        val scheduler = app.getSystemService(JobScheduler::class.java)!!
        val jobId = AndroidCredentialRenewalScheduler.JOB_ID
        compose.onNodeWithText("RainCheck 免责声明").assertIsDisplayed()
        compose.onNodeWithText("账号").assertDoesNotExist()
        compose.onNodeWithText("作者免责声明").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("暂不同意").performClick()
        compose.onNodeWithText("重新查看免责声明").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("账号").assertDoesNotExist()
        assertFalse(DisclaimerConsent.load(app).accepted)
        assertNull(scheduler.getPendingJob(jobId))
        val service = Robolectric.buildService(CredentialRenewalJobService::class.java).create()
        try {
            assertFalse(service.get().onStartJob(null))
        } finally {
            service.destroy()
        }

        compose.onNodeWithText("重新查看免责声明").performClick()
        compose.onNodeWithText("同意并继续").performClick()
        compose.onNodeWithText("账号").assertIsDisplayed()
        assertTrue(DisclaimerConsent.load(app).accepted)
        assertNotNull(scheduler.getPendingJob(jobId))
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("RainCheck 免责声明").assertDoesNotExist()
        compose.onNodeWithText("账号").assertIsDisplayed()
    }
}
