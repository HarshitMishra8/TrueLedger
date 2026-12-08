package com.trueledger.unit.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import org.hibernate.annotations.Immutable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.repository.CrudRepository;

import com.trueledger.ledger.domain.LedgerEntry;
import com.trueledger.ledger.domain.LedgerTransaction;
import com.trueledger.ledger.repository.LedgerEntryRepository;
import com.trueledger.ledger.repository.LedgerTransactionRepository;

/**
 * Application-layer half of ledger immutability (the DB half, triggers + grants, is tested in
 * LedgerDbInvariantsIT). Fails the build if someone later adds a way to change history.
 */
class LedgerAppendOnlyTest {

    private static final List<String> FORBIDDEN_PREFIXES = List.of("delete", "remove", "update", "modify");

    @ParameterizedTest
    @ValueSource(classes = {LedgerTransactionRepository.class, LedgerEntryRepository.class})
    void ledgerRepositoriesCanOnlyInsertAndRead(Class<?> repository) {
        // Extending CrudRepository/JpaRepository would silently inherit deleteById, deleteAll, ...
        assertThat(CrudRepository.class.isAssignableFrom(repository)).as("%s extends CrudRepository", repository).isFalse();

        List<String> methods = Arrays.stream(repository.getMethods()).map(Method::getName).toList();
        assertThat(methods).noneMatch(name -> FORBIDDEN_PREFIXES.stream().anyMatch(name::startsWith));
        assertThat(Arrays.stream(repository.getMethods()))
                .noneMatch(m -> m.isAnnotationPresent(org.springframework.data.jpa.repository.Modifying.class));
    }

    @ParameterizedTest
    @ValueSource(classes = {LedgerTransaction.class, LedgerEntry.class})
    void ledgerEntitiesAreImmutableForHibernate(Class<?> entity) {
        // Without @Immutable, changing a field of a loaded entity would produce an UPDATE at flush.
        assertThat(entity.isAnnotationPresent(Immutable.class)).isTrue();
        assertThat(Arrays.stream(entity.getMethods()).map(Method::getName)).noneMatch(n -> n.startsWith("set"));
    }
}
