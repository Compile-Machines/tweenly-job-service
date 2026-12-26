package com.jianofreo.job.repository;

import com.jianofreo.job.entity.ApiKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ApiKeyRepository extends JpaRepository<ApiKey, Integer> {

    List<ApiKey> findByUserIdOrderByIdDesc(Integer userId);

    Optional<ApiKey> findByKeyHash(String keyHash);

    @Modifying
    @Transactional
    int deleteByIdAndUserId(Integer id, Integer userId);

    /** An update instead of a save: saving could bring back a key that was deleted a moment ago. */
    @Modifying
    @Transactional
    @Query("update ApiKey k set k.lastUsedAt = :now where k.id = :id")
    void used(@Param("id") Integer id, @Param("now") Instant now);
}
