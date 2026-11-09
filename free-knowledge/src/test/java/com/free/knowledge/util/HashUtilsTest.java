package com.free.knowledge.util;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class HashUtilsTest {

    @Test
    void stringAndByteOverloadsAgree() {
        String input = "文档 content";

        assertThat(HashUtils.sha256(input))
                .isEqualTo(HashUtils.sha256(input.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void knownSha256() {
        assertThat(HashUtils.sha256("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
