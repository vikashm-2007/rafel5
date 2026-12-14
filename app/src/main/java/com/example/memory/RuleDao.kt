package com.example.memory

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface RuleDao {
    @Query("SELECT * FROM user_rules ORDER BY updatedAt DESC")
    fun observeAllRules(): Flow<List<RuleEntity>>

    @Query("SELECT * FROM user_rules ORDER BY updatedAt DESC")
    suspend fun getAllRules(): List<RuleEntity>

    @Query("SELECT * FROM user_rules WHERE isActive = 1 ORDER BY updatedAt DESC")
    suspend fun getActiveRules(): List<RuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRule(rule: RuleEntity): Long

    @Update
    suspend fun updateRule(rule: RuleEntity)

    @Query("UPDATE user_rules SET isActive = :active, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setRuleActive(id: Long, active: Boolean, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM user_rules WHERE id = :id")
    suspend fun deleteRuleById(id: Long): Int

    @Query("DELETE FROM user_rules WHERE LOWER(ruleText) LIKE '%' || LOWER(:query) || '%'")
    suspend fun deleteRuleMatching(query: String): Int

    @Query("DELETE FROM user_rules")
    suspend fun clearAllRules()
}
