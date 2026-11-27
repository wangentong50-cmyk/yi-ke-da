package com.example.ykdsummer.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class IsolatedMySqlTestDatabaseTest {

    @Test
    void replacesOnlyTheDatabasePathAndPreservesConnectionOptions() {
        assertThat(IsolatedMySqlTestDatabase.replaceSchema(
                "jdbc:mysql://127.0.0.1:3306/ykd_summer?useUnicode=true&serverTimezone=Asia/Shanghai",
                "ykd_it_0123456789abcdefabcd"))
                .isEqualTo("jdbc:mysql://127.0.0.1:3306/ykd_it_0123456789abcdefabcd"
                        + "?useUnicode=true&serverTimezone=Asia/Shanghai");
    }

    @Test
    void rejectsUnsafeSchemaNamesBeforeBuildingSql() {
        assertThatIllegalArgumentException().isThrownBy(() -> IsolatedMySqlTestDatabase.replaceSchema(
                "jdbc:mysql://127.0.0.1:3306/ykd_summer", "ykd_it_safe`; DROP DATABASE ykd_summer; --"));
    }
}
