package org.uci.proxy.database.traffic

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface TrafficDao {
    /** Suma la fila a la que ya hubiera con la misma clave, en una sola sentencia. */
    @Query(
        "INSERT INTO traffic_usage (day, exit, host, app, up, down) VALUES (:day, :exit, :host, :app, :up, :down) " +
            "ON CONFLICT (day, exit, host, app) DO UPDATE SET up = up + excluded.up, down = down + excluded.down",
    )
    suspend fun add(day: Int, exit: String, host: String, app: String, up: Long, down: Long)

    @Transaction
    suspend fun add(records: List<TrafficUsageRecord>) {
        for (record in records) add(record.day, record.exit, record.host, record.app, record.up, record.down)
    }

    @Query("SELECT day, exit, SUM(up) AS up, SUM(down) AS down FROM traffic_usage WHERE day >= :fromDay GROUP BY day, exit ORDER BY day")
    fun daily(fromDay: Int): Flow<List<DailyTotalRow>>

    @Query(
        "SELECT host AS name, SUM(up) AS up, SUM(down) AS down FROM traffic_usage WHERE day >= :fromDay " +
            "GROUP BY host ORDER BY SUM(up) + SUM(down) DESC LIMIT :limit",
    )
    fun topHosts(fromDay: Int, limit: Int): Flow<List<NamedTotalRow>>

    @Query(
        "SELECT app AS name, SUM(up) AS up, SUM(down) AS down FROM traffic_usage WHERE day >= :fromDay AND app != '' " +
            "GROUP BY app ORDER BY SUM(up) + SUM(down) DESC LIMIT :limit",
    )
    fun topApps(fromDay: Int, limit: Int): Flow<List<NamedTotalRow>>

    @Query("DELETE FROM traffic_usage WHERE day < :day")
    suspend fun deleteBefore(day: Int): Int
}
