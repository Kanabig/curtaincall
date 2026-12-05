package io.github.kanabig.curtaincall.user.repository;

import io.github.kanabig.curtaincall.user.entity.User;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    @Modifying
    @Query(
            "update User u set u.lastActiveAt = :at where u.id = :id and u.role = io.github.kanabig.curtaincall.user.entity.Role.GUEST")
    int touchGuest(@Param("id") long id, @Param("at") Instant at);

    /** 마지막 활동이 기준보다 오래된 게스트를 최대 limit건 지운다. */
    @Modifying
    @Query(
            value = "DELETE FROM users WHERE role = 'GUEST' AND last_active_at < :before LIMIT :limit",
            nativeQuery = true)
    int deleteInactiveGuests(@Param("before") Instant before, @Param("limit") int limit);
}
