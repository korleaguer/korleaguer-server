package com.korleaguer.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {

    Optional<Account> findByProviderAndProviderSubject(Account.Provider provider, String providerSubject);
}
