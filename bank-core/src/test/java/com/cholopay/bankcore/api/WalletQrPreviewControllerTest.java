package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.CholoKeyService;
import com.cholopay.bankcore.service.QrOwnerPreviewClient;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WalletQrPreviewControllerTest {
    @SuppressWarnings("unchecked")
    @Test void customerPreviewRequiresOidcAndNeverCallsPayment() throws Exception {
        var identities=mock(ObjectProvider.class); var identity=mock(OidcCustomerIdentity.class); var service=mock(CholoKeyService.class);
        when(identities.getIfAvailable()).thenReturn(identity);
        UUID customer=UUID.randomUUID(), owner=UUID.fromString("00000000-0000-4000-8000-000000000011");
        when(identity.resolve("good","bank-a")).thenReturn(customer);
        when(service.previewQr("bank-a",owner,customer,"payload")).thenReturn(new CholoKeyService.Preview(owner,"bank-a",UUID.randomUUID(),"hash","secret-key","STATIC",null,"USD",null));
        var ownerPreviews=mock(QrOwnerPreviewClient.class);
        var mvc=MockMvcBuilders.standaloneSetup(new WalletQrPreviewController(identities,service,"bank-a",owner.toString(),"owner-secret",ownerPreviews)).build();
        mvc.perform(post("/v1/wallet/qr/payment-previews").contentType("application/json").content("{\"payload\":\"payload\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/wallet/qr/payment-previews").header("Authorization","Bearer good").contentType("application/json").content("{\"payload\":\"payload\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.recipient").value("••••-key"));
        verify(service).previewQr("bank-a",owner,customer,"payload");
        verifyNoMoreInteractions(service);
    }

    @SuppressWarnings("unchecked")
    @Test void remoteCustomerPreviewUsesAuthenticatedReadOnlyOwnerAndOwnerBoundaryIsReadOnly() throws Exception {
        var identities=mock(ObjectProvider.class); var identity=mock(OidcCustomerIdentity.class); var service=mock(CholoKeyService.class);
        when(identities.getIfAvailable()).thenReturn(identity);
        UUID customer=UUID.randomUUID(), remote=UUID.randomUUID(), local=UUID.randomUUID();
        when(identity.resolve("good","bank-a")).thenReturn(customer);
        UUID qrKey=UUID.randomUUID();
        when(service.previewQr("bank-a",local,customer,"payload")).thenReturn(new CholoKeyService.Preview(remote,null,qrKey,"hash",null,"STATIC",null,null,null));
        when(service.ownerPreview(eq("bank-a"),eq(local),eq("payload"))).thenReturn(new CholoKeyService.Preview(local,"bank-a",UUID.randomUUID(),"hash","••••1234","STATIC",null,"USD",null));
        var ownerPreviews=mock(QrOwnerPreviewClient.class);
        when(ownerPreviews.preview(eq(remote),eq(qrKey),eq("payload"))).thenReturn(new CholoKeyService.Preview(remote,"bank-b",UUID.randomUUID(),"hash","••••1234","STATIC",null,"USD",null));
        var mvc=MockMvcBuilders.standaloneSetup(new WalletQrPreviewController(identities,service,"bank-a",local.toString(),"owner-secret",ownerPreviews)).build();
        mvc.perform(post("/v1/wallet/qr/payment-previews").header("Authorization","Bearer good").contentType("application/json").content("{\"payload\":\"payload\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/v1/qr/owner-previews").header("Authorization","Bearer owner-secret").contentType("application/json").content("{\"payload\":\"payload\"}"))
                .andExpect(status().isOk());
        verify(service).ownerPreview("bank-a",local,"payload");
        verify(ownerPreviews).preview(remote,qrKey,"payload");
    }
}
