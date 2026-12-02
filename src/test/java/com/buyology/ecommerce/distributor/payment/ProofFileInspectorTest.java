package com.buyology.ecommerce.distributor.payment;

import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.payment.service.ProofFileInspector;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Proofs are judged by their bytes: a PDF, PNG or JPEG of at most 10 MB, whatever the name says. */
class ProofFileInspectorTest {

    @Test
    void realFilesPass() {
        assertThat(ProofFileInspector.inspect("%PDF-1.7\n...".getBytes(StandardCharsets.US_ASCII))).isEqualTo(ProofFileInspector.PDF);
        assertThat(ProofFileInspector.inspect(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0}))
                .isEqualTo(ProofFileInspector.PNG);
        assertThat(ProofFileInspector.inspect(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}))
                .isEqualTo(ProofFileInspector.JPEG);
    }

    @Test
    void htmlCalledPdfIsRefused() {
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> ProofFileInspector.inspect(html))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("document_type"));
    }

    @Test
    void emptyAndTooLargeAreRefused() {
        assertThatThrownBy(() -> ProofFileInspector.inspect(new byte[0]))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("document_type"));
        byte[] big = new byte[(int) ProofFileInspector.MAX_BYTES + 1];
        big[0] = 0x25; big[1] = 0x50; big[2] = 0x44; big[3] = 0x46; big[4] = 0x2D;
        assertThatThrownBy(() -> ProofFileInspector.inspect(big))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("document_size"));
    }

    @Test
    void displayNamesLoseTheirPath() {
        assertThat(ProofFileInspector.displayName("C:\\Users\\me\\slip.pdf", ProofFileInspector.PDF)).isEqualTo("slip.pdf");
        assertThat(ProofFileInspector.displayName("../../etc/<x>.png", ProofFileInspector.PNG)).isEqualTo("x.png");
        assertThat(ProofFileInspector.displayName(null, ProofFileInspector.JPEG)).isEqualTo("proof.jpg");
    }
}
