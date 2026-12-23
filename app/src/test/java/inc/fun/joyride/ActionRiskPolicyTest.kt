package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class ActionRiskPolicyTest {
    @Test fun allowsOrdinaryNavigationAndBrowsing() {
        assertFalse(ActionRiskPolicy.evaluate("tap", appPackage = "com.android.chrome", targetNodeLabel = "News").requiresApproval)
        assertFalse(ActionRiskPolicy.evaluate("tap", appPackage = "com.android.chrome", targetNodeLabel = "Display settings").requiresApproval)
        assertFalse(ActionRiskPolicy.evaluate("scroll", appPackage = "com.android.chrome").requiresApproval)
        assertFalse(ActionRiskPolicy.evaluate("swipe", appPackage = "com.android.launcher").requiresApproval)
        assertFalse(ActionRiskPolicy.evaluate("open_app", openAppArg = "YouTube").requiresApproval)
        assertFalse(ActionRiskPolicy.evaluate("type_text", appPackage = "com.android.chrome", textArg = "best coffee near me").requiresApproval)
        assertFalse(ActionRiskPolicy.evaluate("press_key", appPackage = "com.android.chrome", keyArg = "enter").requiresApproval)
    }

    @Test fun requiresApprovalForShellAndSensitiveApps() {
        assertTrue(ActionRiskPolicy.evaluate("run_shell").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("open_app", openAppArg = "Google Pay").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("open_app", openAppArg = "Bitwarden").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("tap", appPackage = "com.google.android.apps.walletnfcrel", targetNodeLabel = "Continue").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("press_key", appPackage = "com.phonepe.app", keyArg = "enter").requiresApproval)
    }

    @Test fun requiresApprovalForRiskyButtonsAndSensitiveInputs() {
        assertTrue(ActionRiskPolicy.evaluate("tap", appPackage = "com.whatsapp", targetNodeLabel = "Send").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("tap", appPackage = "com.android.settings", targetNodeLabel = "Delete account").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("tap", appPackage = "com.example.shop", targetNodeLabel = "Pay now").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("tap", appPackage = "com.example.app", targetNodeLabel = "Allow").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("tap", appPackage = "com.example.app", targetNodeLabel = "Uninstall").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("type_text", appPackage = "com.example.app", textArg = "hello", targetNodeSensitive = true).requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("type_text", appPackage = "com.example.app", textArg = "4111 1111 1111 1111").requiresApproval)
        assertTrue(ActionRiskPolicy.evaluate("type_text", appPackage = "com.example.app", textArg = "my api key is AIzaSy12345").requiresApproval)
    }

    @Test fun doesNotFalseMatchHarmlessSubstrings() {
        assertFalse(ActionRiskPolicy.evaluate("tap", appPackage = "com.example.app", targetNodeLabel = "Sender info").requiresApproval)
        assertFalse(ActionRiskPolicy.evaluate("tap", appPackage = "com.example.app", targetNodeLabel = "Display").requiresApproval)
        assertFalse(ActionRiskPolicy.evaluate("tap", appPackage = "com.example.app", targetNodeLabel = "Payment history").requiresApproval)
    }
}
