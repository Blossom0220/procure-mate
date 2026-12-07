package com.procuremate.mdm.infra;

import com.procuremate.mdm.domain.MdmUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MdmUserRepository extends JpaRepository<MdmUser, Long> {

    Optional<MdmUser> findByUsername(String username);
}
