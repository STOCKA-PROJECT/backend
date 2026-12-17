package com.stocka.backend.modules.devices.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import com.stocka.backend.modules.devices.entity.DeviceUsageEvent;

/**
 * Data access for {@link DeviceUsageEvent}: the usage events of the players (presses of the push
 * button, shows starting and ending).
 */
@Repository
public interface DeviceUsageEventRepository extends JpaRepository<DeviceUsageEvent, Long> {

    /**
     * The events of some boots of a device, to drop the lines already stored and to re-time the
     * ones written before the player knew the time.
     *
     * @param deviceRowId device row id
     * @param bootIds     boot ids
     * @return their events by boot and sequence
     */
    @Query("select e from DeviceUsageEvent e where e.deviceRowId = ?1 and e.bootId in ?2 order by e.bootId asc, e.seq asc")
    List<DeviceUsageEvent> findOfBoots(Integer deviceRowId, Collection<String> bootIds);

    /**
     * The events of a period whose time can be trusted, oldest first.
     *
     * @param deviceRowId device row id
     * @param from        first instant (UTC), inclusive
     * @param to          last instant (UTC), exclusive
     * @return events ordered by time, then boot and sequence
     */
    @Query("select e from DeviceUsageEvent e where e.deviceRowId = ?1 and e.timeReliable = true "
            + "and e.occurredAt >= ?2 and e.occurredAt < ?3 order by e.occurredAt asc, e.bootId asc, e.seq asc")
    List<DeviceUsageEvent> findReliableInPeriod(Integer deviceRowId, LocalDateTime from, LocalDateTime to);

    /**
     * How many reliable events a period has, to refuse a report that would be too large.
     *
     * @param deviceRowId device row id
     * @param from        first instant (UTC), inclusive
     * @param to          last instant (UTC), exclusive
     * @return number of events
     */
    @Query("select count(e) from DeviceUsageEvent e where e.deviceRowId = ?1 and e.timeReliable = true "
            + "and e.occurredAt >= ?2 and e.occurredAt < ?3")
    long countReliableInPeriod(Integer deviceRowId, LocalDateTime from, LocalDateTime to);

    /**
     * How many events of one type a device has whose time is still unknown: they cannot be placed
     * in any period.
     *
     * @param deviceRowId device row id
     * @param type        event type
     * @return number of events
     */
    long countByDeviceRowIdAndTypeAndTimeReliableFalse(Integer deviceRowId, DeviceUsageEvent.Type type);
}
