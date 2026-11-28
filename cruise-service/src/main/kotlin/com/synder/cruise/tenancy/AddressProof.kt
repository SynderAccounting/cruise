package com.synder.cruise.tenancy

/**
 * How a person showed that an address is theirs — what decides whether a company domain's Google sign-in may make an
 * account while sign-up is CLOSED ([CompanyDomains.admits]): Google's sign-in, and nothing else. A link the portal mailed
 * proves only that someone reads the mailbox — a helpdesk's or a group's address may be read by an outsider — so it
 * confirms an address but admits nobody.
 */
sealed interface AddressProof {
    /**
     * A Google sign-in of an address Google has verified (the handler refuses any other), from the Google Workspace whose
     * primary domain is [hostedDomain] (the ID token's `hd`); null for an account no Workspace manages. For an address
     * Google does not host, "verified" says only that it was once — when the Google account was made — so the Workspace
     * is what proves the address is the organization's own today.
     */
    data class Google(
        val hostedDomain: String?,
    ) : AddressProof

    /**
     * A GitHub sign-in of the account's primary address GitHub verified. GitHub manages no organization's domain,
     * so it proves the address is the person's, never that they are the company's: it admits nobody by domain.
     */
    data object GitHub : AddressProof

    /**
     * The link the portal mailed to the address, opened in the browser that asked for it — how an Atlassian sign-in proves
     * its address. It confirms the address and admits nobody by domain, as every mailed link.
     */
    data object MailedLink : AddressProof
}
