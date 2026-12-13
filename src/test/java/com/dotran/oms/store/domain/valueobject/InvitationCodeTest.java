package com.dotran.oms.store.domain.valueobject;

import com.dotran.oms.core.exception.ValidationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("InvitationCode")
class InvitationCodeTest {

    /** Known vector, shared with A2b's accept: 32 zero bytes → this code → this SHA-256 of the code string. */
    static final String ZERO_CODE = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    static final String ZERO_HASH = "0f007385b6f9d4b7eeb2748605afe1a984a0a3bfa3f014d09e2a784ce9e5cd1a";

    @Test
    @DisplayName("32 bytes → 43 base64url characters; hash = SHA-256 of the string (known vector)")
    void vector() {
        InvitationCode code = InvitationCode.fromBytes(new byte[32]);
        assertThat(code.reveal()).isEqualTo(ZERO_CODE).hasSize(43);
        assertThat(HexFormat.of().formatHex(code.hash())).isEqualTo(ZERO_HASH);
        assertThat(code.hash()).hasSize(32);
        assertThat(InvitationCode.parse(ZERO_CODE)).isEqualTo(code);
        assertThat(InvitationCode.parse(ZERO_CODE).hash()).isEqualTo(code.hash());
    }

    @Test
    @DisplayName("parse refuses every other shape with a 400 that does not echo the value; toString is redacted")
    void shapes() {
        for (String bad : new String[]{null, "", ZERO_CODE.substring(1), ZERO_CODE + "A", ZERO_CODE.replace('A', '+'),
                ZERO_CODE.substring(1) + "=", " " + ZERO_CODE.substring(1)}) {
            assertThatThrownBy(() -> InvitationCode.parse(bad)).isInstanceOf(ValidationException.class)
                    .hasMessage("Invalid invitation code");
        }
        assertThat(InvitationCode.parse(ZERO_CODE).toString()).doesNotContain("AAAA").contains("redacted");
        assertThatThrownBy(() -> InvitationCode.fromBytes(new byte[31])).isInstanceOf(IllegalArgumentException.class);
    }
}
