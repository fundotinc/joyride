package inc.`fun`.joyride.skydive

/**
 * Pure-JVM policy determining whether a Gemini Live UI action requires explicit user
 * approval in SMART (sensitive-only) mode. Harmless browsing/navigation proceeds smoothly;
 * sensitive information, irreversible/destructive tasks, payments, and security prompts
 * always trigger the approval pop-up (with voice passphrase support).
 */
internal object ActionRiskPolicy {
    data class Decision(val requiresApproval: Boolean, val reason: String = "")

    private val sensitiveAppTokens = listOf(
        "bank", "upi", "paytm", "phonepe", "phone pe", "gpay", "google pay", "apple pay",
        "samsung pay", "amazon pay", "tez", "bhim", "paypal", "venmo",
        "cashapp", "stripe", "razorpay", "wallet", "creditcard", "binance", "coinbase",
        "metamask", "trustwallet", "1password", "one password", "bitwarden", "lastpass", "keepass",
        "dashlane", "protonpass", "authenticator", "authy", "totp", "permissioncontroller",
        "packageinstaller", "keychain", "biometric",
    )

    private val riskyTapPhrases = listOf(
        "pay now", "send money", "transfer money", "checkout", "buy now", "place order",
        "purchase", "withdraw", "deposit", "subscribe", "confirm payment", "upi pin",
        "delete", "erase", "uninstall", "factory reset", "wipe", "clear data",
        "remove account", "close account", "deactivate", "revoke", "purge",
        "send message", "place call", "call now", "publish",
        "grant permission", "authorize", "install anyway", "usb debugging",
        "device admin", "disable protection", "turn off", "sign out", "log out",
        "password", "passcode", "secret key", "api key",
    )

    // Whole-word triggers that are short/common so substrings like "sender", "payment history",
    // "spin", or "display" don't false-match.
    private val riskyTapWholeWords = setOf(
        "send", "post", "buy", "pay", "delete", "erase", "remove", "uninstall",
        "confirm", "submit", "reset", "allow", "grant", "install", "transfer",
        "checkout", "revoke", "call", "otp", "pin", "cvv", "password", "passcode",
        "authorize", "approve", "wipe", "format",
    )

    private val secretTextKeywords = listOf(
        "password", "passcode", "passwd", "api key", "apikey", "secret", "token",
        "cvv", "cvc", "otp", "ssn", "aadhaar", "aadhar", "private key", "seed phrase",
        "recovery phrase", "sk-", "aiza", "ghp_", "glpat-", "xoxb-",
    )

    private val cardNumberRegex = Regex("(?:\\d[ -]?){13,19}")
    private val wordSplitRegex = Regex("[^a-z0-9]+")

    fun isSensitiveApp(packageOrName: String?): Boolean {
        val lower = packageOrName.orEmpty().lowercase()
        if (lower.isEmpty()) return false
        return sensitiveAppTokens.any { it in lower }
    }

    fun isSensitiveText(text: String, targetNodeLabel: String = "", appPackage: String = ""): String? {
        if (text.isBlank()) return null
        if (isSensitiveApp(appPackage)) return "Typing inside a sensitive app"
        val lower = text.lowercase()
        val nodeLower = targetNodeLabel.lowercase()
        if (nodeLower.contains("[redacted]") ||
            listOf("password", "passcode", "pin", "otp", "cvv", "card number", "secret", "token").any { it in nodeLower }
        ) {
            return "Typing into a sensitive field"
        }
        if (secretTextKeywords.any { it in lower }) return "Text contains sensitive credentials"
        if (cardNumberRegex.containsMatchIn(text)) {
            val digits = text.filter { it.isDigit() }
            if (digits.length in 13..19) return "Text looks like a card number"
        }
        return null
    }

    fun isRiskyLabel(label: String?): String? {
        val lower = label.orEmpty().trim().lowercase()
        if (lower.isEmpty()) return null
        if (lower == "[redacted]") return "Sensitive/password field"
        riskyTapPhrases.firstOrNull { it in lower }?.let { return "Sensitive action (\"$it\")" }
        val words = lower.split(wordSplitRegex).filter { it.isNotEmpty() }.toSet()
        riskyTapWholeWords.firstOrNull { it in words }?.let { return "Sensitive action (\"$it\")" }
        return null
    }

    fun evaluate(
        toolName: String,
        appPackage: String = "",
        textArg: String = "",
        openAppArg: String = "",
        keyArg: String = "",
        targetNodeLabel: String = "",
        targetNodeSensitive: Boolean = false,
    ): Decision = when (toolName) {
        "run_shell" -> Decision(true, "Background ADB shell command")
        "wait", "scroll", "swipe" -> Decision(false)
        "open_app" -> {
            if (isSensitiveApp(openAppArg)) Decision(true, "Opening sensitive app: $openAppArg")
            else Decision(false)
        }
        "type_text" -> {
            if (targetNodeSensitive) Decision(true, "Typing into password/sensitive field")
            else isSensitiveText(textArg, targetNodeLabel, appPackage)
                ?.let { Decision(true, it) }
                ?: Decision(false)
        }
        "tap", "long_press" -> {
            when {
                targetNodeSensitive -> Decision(true, "Interacting with password/sensitive field")
                isSensitiveApp(appPackage) -> Decision(true, "Action inside sensitive app ($appPackage)")
                else -> isRiskyLabel(targetNodeLabel)?.let { Decision(true, it) } ?: Decision(false)
            }
        }
        "press_key" -> {
            val k = keyArg.trim().lowercase()
            if ((k == "enter" || k == "return") && isSensitiveApp(appPackage)) {
                Decision(true, "Submitting inside sensitive app ($appPackage)")
            } else {
                Decision(false)
            }
        }
        else -> Decision(false)
    }
}
