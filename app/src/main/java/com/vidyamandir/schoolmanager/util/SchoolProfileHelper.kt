package com.vidyamandir.schoolmanager.util

import android.content.Context

data class SchoolProfileInfo(
    val schoolName: String,
    val address: String,
    val contactNumber: String,
    val email: String
)

object SchoolProfileHelper {
    private const val PROFILE_PREFS = "vv_school_profile"
    const val DEFAULT_SCHOOL_NAME = "Vivekananda Vidyamandir"
    const val DEFAULT_ADDRESS = "NETAJEE PARA, WARD NO-03, DHUPGURI : JALPAIGURI"
    const val DEFAULT_SHORT_ADDRESS = "Dhupguri, Jalpaiguri"

    fun load(context: Context): SchoolProfileInfo {
        val prefs = context.applicationContext.getSharedPreferences(PROFILE_PREFS, Context.MODE_PRIVATE)
        val name = prefs.getString("school_name", DEFAULT_SCHOOL_NAME)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_SCHOOL_NAME
        val address = prefs.getString("address", "")?.trim().orEmpty()
        val contact = prefs.getString("contact_number", "")?.trim().orEmpty()
        val email = prefs.getString("email", "")?.trim().orEmpty()
        return SchoolProfileInfo(
            schoolName = name,
            address = address,
            contactNumber = contact,
            email = email
        )
    }

    fun addressOrDefault(context: Context, fallback: String = DEFAULT_SHORT_ADDRESS): String {
        val addr = load(context).address
        return if (addr.isNotBlank()) addr else fallback
    }
}
