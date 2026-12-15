package app.pact.macalert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CodeFinderTest {
    private fun finds(code: String, message: String) = assertEquals(message, code, CodeFinder.find(message))
    private fun nothing(message: String) = assertNull(message, CodeFinder.find(message))

    @Test
    fun bankCodes() {
        finds("123456", "123456 is the OTP for txn of INR 5,000.00 at AMAZON on your card ending 4321. Valid for 10 mins. Do not share OTP with anyone.")
        finds("876543", "Your OTP for transaction of Rs.499.00 on HDFC Bank card xx1234 is 876543. Valid till 12:45:10. Never share it.")
        finds("482913", "Dear Customer, 482913 is your One Time Password for NetBanking login. Do not share it. -SBI")
        finds("309415", "OTP is 309415 for Rs 1200.50 txn on ICICI Bank Card XX7788 at FLIPKART. Call 18002662 if not you.")
        finds("556677", "Use 556677 as OTP to add beneficiary A/c 99887766. Not you? SMS BLOCK to 5676766")
        finds("7712", "Your Amazon delivery OTP is 7712. Share it with the agent on 15 Dec 2026.")
    }

    @Test
    fun loginCodes() {
        finds("123456", "G-123456 is your Google verification code.")
        finds("123456", "123-456 is your Instagram code. Don't share it.")
        finds("482913", "<#> Your WhatsApp code: 482-913\nDon't share this code with others\n4sgLq1p5sV6")
        finds("9041", "Your Uber code is 9041. Never share this code. Reply STOP to 46 46 to unsubscribe.")
        finds("731902", "731902 is your OTP\n@example.com #731902")
        finds("7KX2Q9", "Your verification code is 7KX2Q9. It expires in 15 minutes.")
        finds("654321", "Microsoft: Use security code 654321 to verify your account")
        finds("204518", "Enter OTP: 204518 to login. Valid for 5 minutes.")
        finds("518204", "आपका ओटीपी 518204 है")
        finds("2026", "Your OTP is 2026")
    }

    /** Wordings seen on the phone, with made-up numbers. */
    @Test
    fun realWordings() {
        finds("482913", "Use OTP 482913 to verify your mobile number on Shop. OTP is valid for 5 minutes only.\n@www.shop.example #482913")
        finds("482913", "Your TATA 1mg OTP is 482913. Stay safe and healthy :) Message ID: QVRZBd4yGDH")
        finds("482913", "Dear Customer, Your one time password is 482913 and is valid for 5 mins.\n\n@www.shop.example #482913 -SHOP -Shop 247")
        finds("482913", "Your CIBIL OTP is 482913 (Ref: CIB771204). It is valid for 180 seconds.R5COfbv/QGF -CIBIL")
        finds("482913", "Dear User 482913 is OTP for Online Permit Booking Registration. Valid for 10 minutes. Thank You")
        nothing("Amount Spent: Rs.649 with HDFC Bank Credit Card 4321 at NETFLIX on 2026-12-15:01:53:50 This transaction was completed without any additional authentication factor mandated by RBI. Not You? To Block and Reissue, please call 18002586161 or SMS BLOCK CC 4321 to 7308080808")
        nothing("Total amount: INR 12,345.67\nDue date: January 02, 2027\n\nTap on the link to pay: https://link.cred.club/CREDIN/link/G5My__12 and avoid late payment fees. - CRED")
    }

    @Test
    fun messagesWithoutACode() {
        nothing("Rs 5000 debited from A/c XX1234 on 15-12-26. Ref 604512. Avl bal Rs 12345. Never share your OTP or PIN.")
        nothing("INR 2,499.00 spent on card ending 4321 at SWIGGY. Not you? Call 18002662. Do not share OTP.")
        nothing("Use code SAVE2000 for 20% off on your next order above Rs 4999!")
        nothing("Use code 5000 for a discount this weekend")
        nothing("Your parcel will reach PIN code 249401 tomorrow. Order 88213455.")
        nothing("Never share your OTP, PIN or password with anyone. Bank staff will not ask. Call 1800 for help.")
        nothing("See you at 1830, table 4567")
        nothing("Your account statement for Dec 2026 is ready. The password is your PAN in capitals.")
        nothing("")
    }
}
