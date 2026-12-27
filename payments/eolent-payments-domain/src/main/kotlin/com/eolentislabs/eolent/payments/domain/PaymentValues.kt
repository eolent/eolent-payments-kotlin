package com.eolentislabs.eolent.payments.domain

import java.math.BigDecimal
import java.math.RoundingMode

/** The kinds of a payment record (PRD section 3). */
public object PaymentKinds {
    /** Money received. */
    public const val PAYMENT: String = "payment"

    /** Money given back for an earlier payment. */
    public const val REFUND: String = "refund"

    /** A record made by mistake is cancelled. */
    public const val REVERSAL: String = "reversal"
}

/** Where the payer was (PRD section 3). */
public object PaymentChannels {
    /** In personal contact, or at the seller's premises or vehicle. */
    public const val IN_PERSON: String = "inPerson"

    /** Not in contact. */
    public const val REMOTE: String = "remote"

    /** Cash collected by a postal service and transferred. */
    public const val POSTAL_COLLECTION: String = "postalCollection"

    public val all: List<String> = listOf(IN_PERSON, REMOTE, POSTAL_COLLECTION)

    public fun isValid(channel: String?): Boolean = channel != null && channel in all
}

/** How the money moved (PRD section 3). The list is the one of an invoice's payment method in Invoicing. */
public object PaymentMethods {
    public const val BANK_TRANSFER: String = "bankTransfer"
    public const val QR_PAYMENT: String = "qrPayment"
    public const val CASH: String = "cash"
    public const val CARD: String = "card"
    public const val CASH_ON_DELIVERY: String = "cashOnDelivery"
    public const val VOUCHER: String = "voucher"
    public const val CHEQUE: String = "cheque"
    public const val VIRTUAL_ASSET: String = "virtualAsset"
    public const val OFFSET: String = "offset"
    public const val OTHER: String = "other"

    /** Every method, in the order of the PRD. */
    public val all: List<String> =
        listOf(BANK_TRANSFER, QR_PAYMENT, CASH, CARD, CASH_ON_DELIVERY, VOUCHER, CHEQUE, VIRTUAL_ASSET, OFFSET, OTHER)

    public fun isValid(method: String?): Boolean = method != null && method in all

    /** The method as the last part of the name of its channel default setting: `bankTransfer` is `BankTransfer`. */
    public fun settingSuffix(method: String): String {
        require(method.isNotEmpty()) { "A method is not empty." }
        return method.replaceFirstChar { it.uppercaseChar() }
    }
}

/** The rules of money in this module: amounts are [BigDecimal] with two places, never a floating-point number. */
public object MoneyRules {
    /** The decimals of every currency in v1, as in Invoicing. */
    public const val DECIMALS: Int = 2

    /** The largest amount a column holds: twelve digits and two decimals. */
    public val max: BigDecimal = BigDecimal("999999999999.99")

    /** Rounds half away from zero to the two decimals of the currency (PRD R3). */
    public fun round(amount: BigDecimal): BigDecimal = amount.setScale(DECIMALS, RoundingMode.HALF_UP)

    /** Whether the amount has no more decimals than a currency has. */
    public fun hasValidDecimals(amount: BigDecimal): Boolean = amount.stripTrailingZeros().scale() <= DECIMALS
}
