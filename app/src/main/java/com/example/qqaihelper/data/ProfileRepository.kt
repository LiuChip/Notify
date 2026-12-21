package com.example.qqaihelper.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** 画像事实的最小读取形状（注入 prompt 只需要这三个字段）。 */
data class ProfileFact(
    val id: Long,
    val fact: String,
    val confidence: Double,
    val category: String = "general",
    val profileKey: String? = null,
    val description: String? = null
)

/** 管理端的完整条目；时间字段均为 epoch milliseconds。 */
data class ProfileEntry(
    val id: Long,
    val fact: String,
    val confidence: Double,
    val source: String?,
    val lastUsed: Long?,
    val useCount: Long,
    val expiresAt: Long?,
    val status: String,
    val createdAt: Long,
    val isExpired: Boolean,
    val category: String = "general",
    val profileKey: String? = null,
    val description: String? = null,
    val updatedAt: Long = createdAt
)

/**
 * 用户画像仓库。以 ISO-8601 UTC 文本持久化时间，API 边界使用 epoch milliseconds。
 * 仅已确认、未过期事实可进入 prompt；按最近使用时间倒序、未使用时回退到创建时间。
 * 分析请求收到模型响应后，通过 [recordExposure] 记录实际发送的事实。
 */
class ProfileRepository(private val helper: SQLiteOpenHelper) {

    /** 兼容任务 10 的直接插入。新用户操作走 [upsertUserFact]，Agent 仅走 [propose]。 */
    fun insert(
        fact: String,
        confidence: Double,
        source: String?,
        expiresAt: Long?,
        now: Long,
        category: String = "general",
        profileKey: String? = null,
        description: String? = null
    ): Long = insertFact(helper.writableDatabase, factValues(fact, confidence, source, expiresAt, category, profileKey, description), ACTIVE, now)

    /** Agent 推断只保存到待确认队列，不能隐式更新或替换现有事实。 */
    fun propose(
        fact: String,
        confidence: Double,
        source: String?,
        expiresAt: Long?,
        now: Long,
        category: String = "general",
        profileKey: String? = null,
        description: String? = null
    ): Long = insertFact(helper.writableDatabase, factValues(fact, confidence, source, expiresAt, category, profileKey, description), PENDING, now)

    /** 只能确认待确认事实；已过期事实仍须调整过期时间才能注入。 */
    fun confirm(id: Long, now: Long): Boolean {
        val db = helper.writableDatabase
        return db.inTransaction {
            val updated = db.update(
                TABLE, ContentValues().apply { put("status", ACTIVE); put("updated_at", ScheduleTime.iso(now)) },
                "id = ? AND status = 'pending' AND $USER_FACT", arrayOf(id.toString())
            ) != 0
            if (updated) trimActive(db, id, ScheduleTime.iso(now))
            updated
        }
    }

    /**
     * 用户明确提交新事实或编辑并启用现有事实。编辑保留 id、创建时间和使用统计；
     * 非空 id 已不存在时返回 null，不复活被删除的事实。
     */
    fun upsertUserFact(
        id: Long?,
        fact: String,
        confidence: Double,
        source: String?,
        expiresAt: Long?,
        now: Long,
        category: String = "general",
        profileKey: String? = null,
        description: String? = null
    ): Long? {
        val values = factValues(fact, confidence, source, expiresAt, category, profileKey, description)
        values.put("updated_at", ScheduleTime.iso(now))
        val db = helper.writableDatabase
        return db.inTransaction {
            val savedId = if (id == null) {
                insertFact(db, values, ACTIVE, now)
            } else {
                values.put("status", ACTIVE)
                if (db.update(TABLE, values, "id = ? AND $USER_FACT", arrayOf(id.toString())) == 0) {
                    return@inTransaction null
                }
                id
            }
            trimActive(db, savedId, ScheduleTime.iso(now))
            savedId
        }
    }

    fun delete(id: Long): Boolean =
        helper.writableDatabase.delete(TABLE, "id = ? AND $USER_FACT", arrayOf(id.toString())) != 0

    /** 只降不升：过期条目仍保留来源、状态、过期时间和其他元数据供用户核对。 */
    fun downgradeExpired(now: Long): Int = downgradeExpired(helper.writableDatabase, ScheduleTime.iso(now))

    /** 管理视图含待确认、停用和过期条目；同时持久化过期降级。 */
    fun listForManagement(now: Long): List<ProfileEntry> {
        val db = helper.writableDatabase
        val nowIso = ScheduleTime.iso(now)
        return db.inTransaction {
            downgradeExpired(db, nowIso)
            db.rawQuery(
                "SELECT * FROM profile WHERE $USER_FACT ORDER BY category, CASE WHEN status = 'pending' THEN 0 ELSE 1 END, $LRU_ORDER",
                null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(mapEntry(cursor, now))
                }
            }
        }
    }

    /** 有效画像最多 30 条；空或负 limit 都不返回行。 */
    fun queryTop(limit: Int, now: Long): List<ProfileFact> {
        if (limit <= 0) return emptyList()
        return helper.readableDatabase.rawQuery(
            """
            SELECT id, fact, confidence, category, profile_key, description FROM profile
            WHERE $EFFECTIVE
            ORDER BY $LRU_ORDER
            LIMIT ?
            """.trimIndent(),
            arrayOf(ScheduleTime.iso(now), limit.coerceAtMost(MAX_ACTIVE).toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(ProfileFact(
                    cursor.getLong(0), cursor.getString(1), cursor.getDouble(2), cursor.getString(3),
                    if (cursor.isNull(4)) null else cursor.getString(4),
                    if (cursor.isNull(5)) null else cursor.getString(5)
                ))
            }
        }
    }

    /** Returns only facts relevant to this request, keeping unrelated profile details out of prompts. */
    fun queryRelevant(limit: Int, now: Long, source: InputSource, requestText: String): List<ProfileFact> {
        if (limit <= 0) return emptyList()
        val text = normalize(requestText)
        return queryTop(MAX_ACTIVE, now).asSequence()
            .filter { entry -> isRelevant(entry, source, text) }
            .take(limit.coerceAtMost(MAX_ACTIVE))
            .toList()
    }

    /** 保留已有协调器的调用签名。 */
    fun listTopN(now: Long, limit: Int): List<ProfileFact> = queryTop(limit, now)

    /** 原子累计命中；迟到的命中不会把 last_used 往回拨。未知或无效事实不记命中。 */
    fun markUsed(id: Long, now: Long) {
        val nowIso = ScheduleTime.iso(now)
        helper.writableDatabase.execSQL(
            """
            UPDATE profile
            SET $INCREMENT_USAGE
            WHERE id = ? AND $EFFECTIVE
            """.trimIndent(),
            arrayOf(nowIso, nowIso, id.toString(), nowIso)
        )
    }

    /** 原子记录一次响应对应的发送记录，即使某条事实在请求期间失效。 */
    internal fun recordExposure(ids: List<Long>, now: Long) {
        if (ids.isEmpty()) return
        val nowIso = ScheduleTime.iso(now)
        val placeholders = ids.joinToString(",") { "?" }
        helper.writableDatabase.execSQL(
            """
            UPDATE profile
            SET $INCREMENT_USAGE
            WHERE id IN ($placeholders)
            """.trimIndent(),
            (listOf(nowIso, nowIso) + ids.map(Long::toString)).toTypedArray()
        )
    }

    private fun factValues(
        fact: String,
        confidence: Double,
        source: String?,
        expiresAt: Long?,
        category: String,
        profileKey: String?,
        description: String?
    ) =
        ContentValues().apply {
            require(fact.isNotBlank())
            require(confidence in 0.0..1.0)
            put("fact", fact.trim())
            put("category", category.trim().ifBlank { "general" })
            put("profile_key", profileKey?.trim()?.takeIf(String::isNotEmpty))
            put("description", description?.trim()?.takeIf(String::isNotEmpty))
            put("confidence", confidence)
            put("source", source)
            put("expires_at", expiresAt?.let(ScheduleTime::iso))
        }

    private fun insertFact(db: SQLiteDatabase, values: ContentValues, status: String, now: Long): Long {
        values.put("status", status)
        values.put("created_at", ScheduleTime.iso(now))
        values.put("updated_at", ScheduleTime.iso(now))
        return db.insertOrThrow(TABLE, null, values)
    }

    private fun downgradeExpired(db: SQLiteDatabase, nowIso: String): Int = db.update(
        TABLE, ContentValues().apply { put("confidence", EXPIRED_CONFIDENCE); put("updated_at", nowIso) },
        "expires_at < ? AND confidence > ?", arrayOf(nowIso, EXPIRED_CONFIDENCE.toString())
    )

    /** 保留刚经用户确认/编辑的事实，从其余有效事实中停用最久未用的条目。 */
    private fun trimActive(db: SQLiteDatabase, savedId: Long, nowIso: String) {
        db.execSQL(
            """
            UPDATE profile SET status = 'inactive', updated_at = ?
            WHERE EXISTS (SELECT 1 FROM profile WHERE id = ? AND $EFFECTIVE)
              AND id IN (
                SELECT id FROM profile
                WHERE id != ? AND $EFFECTIVE
                ORDER BY $LRU_ORDER
                LIMIT -1 OFFSET ?
              )
            """.trimIndent(),
            arrayOf(nowIso, savedId.toString(), nowIso, savedId.toString(), nowIso, (MAX_ACTIVE - 1).toString())
        )
    }

    private fun mapEntry(cursor: Cursor, now: Long): ProfileEntry = with(cursor) {
        fun timestamp(column: String): Long? = getString(getColumnIndexOrThrow(column))
            ?.takeIf(String::isNotBlank)?.let(ScheduleTime::epoch)
        val expiresAt = timestamp("expires_at")
        ProfileEntry(
            id = getLong(getColumnIndexOrThrow("id")),
            fact = getString(getColumnIndexOrThrow("fact")),
            confidence = getDouble(getColumnIndexOrThrow("confidence")),
            source = getString(getColumnIndexOrThrow("source")),
            lastUsed = timestamp("last_used"),
            useCount = getLong(getColumnIndexOrThrow("use_count")),
            expiresAt = expiresAt,
            status = getString(getColumnIndexOrThrow("status")),
            createdAt = ScheduleTime.epoch(getString(getColumnIndexOrThrow("created_at"))),
            isExpired = expiresAt != null && expiresAt < now,
            category = getString(getColumnIndexOrThrow("category")),
            profileKey = getString(getColumnIndexOrThrow("profile_key")),
            description = getString(getColumnIndexOrThrow("description")),
            updatedAt = timestamp("updated_at") ?: timestamp("created_at")!!
        )
    }

    private fun isRelevant(entry: ProfileFact, source: InputSource, normalizedText: String): Boolean {
        if (normalizedText.isBlank()) return false
        val category = normalize(entry.category)
        val aliases = CATEGORY_SIGNALS.entries
            .firstOrNull { (name, signals) ->
                category == name || category.contains(name) || name.contains(category) || signals.any(category::contains)
            }
            ?.value
            .orEmpty()
        val mentionedCategory = aliases.any(normalizedText::contains) || category.length >= 2 && normalizedText.contains(category)
        if (mentionedCategory) return true

        val fields = listOfNotNull(entry.profileKey, entry.description, entry.fact).map(::normalize)
        val exactPhraseMatch = fields.any { field ->
            field.length >= 3 && (normalizedText.contains(field) || field.split(Regex("\\s+"))
                .filter { it.length >= 4 }.any(normalizedText::contains))
        }
        if (exactPhraseMatch) return true

        // Eligibility notices commonly mention the audience while the stored fact names the user.
        // Include only audience-related categories for that classification decision.
        return source == InputSource.NOTIFICATION &&
            AUDIENCE_SIGNALS.any(normalizedText::contains) && category in AUDIENCE_CATEGORIES
    }

    private fun normalize(value: String): String = value.trim().lowercase()

    private companion object {
        const val TABLE = "profile"
        const val ACTIVE = "active"
        const val PENDING = "pending"
        const val MAX_ACTIVE = 30
        const val EXPIRED_CONFIDENCE = 0.3
        const val USER_FACT = "(source IS NULL OR source != 'internal:capture-rule-migration-v1')"
        const val EFFECTIVE = "status = 'active' AND $USER_FACT AND (expires_at IS NULL OR expires_at >= ?)"
        const val LRU_ORDER = "COALESCE(last_used, created_at) DESC, id ASC"
        const val INCREMENT_USAGE = "last_used = MAX(COALESCE(last_used, ?), ?), use_count = use_count + 1"
        val AUDIENCE_CATEGORIES = setOf("identity", "身份", "role", "职责", "responsibility", "student", "学业", "course", "课程", "registration", "报名", "membership", "成员")
        val AUDIENCE_SIGNALS = listOf("only", "仅", "限", "student", "学生", "本科", "研究生", "报名", "注册", "申请", "成员", "负责人", "组织者", "staff", "employee", "participant", "报名者", "适用对象")
        val CATEGORY_SIGNALS = mapOf(
            "identity" to listOf("identity", "身份", "student", "学生", "本科", "研究生"),
            "role" to listOf("role", "职责", "负责人", "组织者", "工作", "position"),
            "responsibility" to listOf("responsibility", "职责", "负责人", "组织者", "coordinator"),
            "student" to listOf("student", "学生", "本科", "研究生", "学业"),
            "education" to listOf("education", "学业", "专业", "课程", "course", "major"),
            "course" to listOf("course", "课程", "class", "学期", "semester"),
            "registration" to listOf("registration", "报名", "注册", "申请", "applicant", "participant"),
            "membership" to listOf("membership", "成员", "member", "student", "学生", "participant"),
            "location" to listOf("location", "地点", "校区", "地址", "教室", "campus", "room"),
            "reminder" to listOf("reminder", "提醒", "通知", "alarm", "preference", "偏好")
        )
    }
}
