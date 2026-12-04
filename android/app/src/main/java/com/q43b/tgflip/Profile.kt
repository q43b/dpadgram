package com.q43b.tgflip

import org.json.JSONObject

// A person's profile from GET /profile. username and phone are null when not set or
// hidden by their privacy settings; phone comes with its "+".
data class Profile(
    val id: Long,
    val name: String,
    val username: String?,
    val phone: String?,
    val photo: String?,
    val bot: Boolean,
    val status: UserStatus? = null,  // since 2.0
    val blocked: Boolean = false,  // I blocked them (2.0)
    val bio: String? = null,  // what they wrote about themselves (2.0)
) {
    companion object {
        fun fromJson(json: JSONObject) = Profile(
            id = json.getLong("id"),
            name = json.optString("name"),
            username = if (json.isNull("username")) null else json.getString("username"),
            phone = if (json.isNull("phone")) null else json.getString("phone"),
            photo = if (json.isNull("photo")) null else json.getString("photo"),
            bot = json.optBoolean("bot"),
            status = UserStatus.fromJson(json.optJSONObject("status")),
            blocked = json.optBoolean("blocked"),
            bio = if (json.isNull("bio")) null else json.getString("bio").takeIf { it.isNotEmpty() },
        )
    }
}
