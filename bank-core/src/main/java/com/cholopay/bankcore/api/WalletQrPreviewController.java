package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.CholoKeyService;
import com.cholopay.bankcore.service.CholoKeyDirectoryClient;
import com.cholopay.bankcore.service.QrOwnerPreviewClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class WalletQrPreviewController {
    private final ObjectProvider<OidcCustomerIdentity> identities;
    private final CholoKeyService service;
    private final String participant;
    private final UUID participantId;
    private final String ownerToken;
    private final QrOwnerPreviewClient ownerPreviews;

    public WalletQrPreviewController(ObjectProvider<OidcCustomerIdentity> identities, CholoKeyService service,
            @Value("${cholopay.participant-id:}") String participant,
            @Value("${PARTICIPANT_UUID:}") String participantId,
            @Value("${QR_OWNER_CLAIM_TOKEN:}") String ownerToken, QrOwnerPreviewClient ownerPreviews) {
        this.identities=identities; this.service=service; this.participant=participant;
        this.participantId=parse(participantId); this.ownerToken=ownerToken==null?"":ownerToken; this.ownerPreviews=ownerPreviews;
    }

    @PostMapping("/v1/wallet/qr/payment-previews")
    public ResponseEntity<?> preview(@RequestHeader(value="Authorization", required=false) String auth,
            @RequestBody(required=false) PreviewRequest request) {
        String token=bearer(auth);
        if (token==null) return problem(401,"unauthorized");
        var identity=identities.getIfAvailable();
        if (identity==null || participant==null || participant.isBlank()) return problem(503,"configuration_missing");
        if (request==null || request.payload()==null || request.payload().isBlank()) return problem(400,"invalid_request");
        try {
            UUID customer=identity.resolve(token,participant);
            CholoKeyService.Preview p=service.previewQr(participant,participantId,customer,request.payload());
            if (p.ownerParticipantId()==null) return problem(503,"preview_unavailable");
            if (!p.ownerParticipantId().equals(participantId)) {
                p=ownerPreviews.preview(p.ownerParticipantId(),p.qrKeyId(),request.payload());
            }
            return ResponseEntity.ok(new PreviewResponse(p.ownerParticipantId(),p.qrKeyId(),p.payloadHash(),p.ownerParticipantCode(),mask(p.recipientKey()),p.kind(),p.amountMinor(),p.currency(),p.reference()));
        } catch (SecurityException e) { return problem(401,"unauthorized"); }
          catch (CholoKeyService.PreviewRejectedException e) { return problem(409,"qr_unavailable"); }
          catch (QrOwnerPreviewClient.OwnerQrRejectedException e) { return problem(409,"qr_rejected"); }
          catch (QrOwnerPreviewClient.PreviewUnavailableException | CholoKeyDirectoryClient.DirectoryException | IllegalStateException | org.springframework.dao.DataAccessException e) { return problem(503,"preview_unavailable"); }
    }

    /** Read-only owner boundary. It verifies the supplied QR locally and never creates a claim. */
    @PostMapping("/v1/qr/owner-previews")
    public ResponseEntity<?> ownerPreview(@RequestHeader(value="Authorization", required=false) String auth,
            @RequestBody(required=false) OwnerPreviewRequest request) {
        if (ownerToken.isBlank() || auth==null || !MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8),("Bearer "+ownerToken).getBytes(StandardCharsets.UTF_8))) return problem(401,"unauthorized");
        if (request==null || request.payload()==null || request.payload().isBlank() || participantId==null || participant==null || participant.isBlank()) return problem(503,"owner_preview_unavailable");
        try {
            CholoKeyService.Preview p=service.ownerPreview(participant,participantId,request.payload());
            return ResponseEntity.ok(new PreviewResponse(p.ownerParticipantId(),p.qrKeyId(),p.payloadHash(),p.ownerParticipantCode(),mask(p.recipientKey()),p.kind(),p.amountMinor(),p.currency(),p.reference()));
        } catch (CholoKeyService.PreviewRejectedException e) { return problem(409,"qr_rejected"); }
          catch (RuntimeException e) { return problem(503,"owner_preview_unavailable"); }
    }
    private static String bearer(String auth) { return auth!=null && auth.regionMatches(true,0,"Bearer ",0,7) && auth.length()>7?auth.substring(7):null; }
    private static UUID parse(String value) { try{return UUID.fromString(value);}catch(RuntimeException e){return null;} }
    private static String mask(String s) { return s==null?null:s.length()<5?"••••":"••••"+s.substring(s.length()-4); }
    private static ResponseEntity<CholoKeyController.Problem> problem(int status,String code) { return ResponseEntity.status(status).contentType(MediaType.valueOf("application/problem+json")).body(new CholoKeyController.Problem("https://api.cholopay.dev/problems/"+code,"Solicitud no válida",status,"La vista previa QR no está disponible",code)); }
    public record PreviewRequest(String payload) {}
    public record OwnerPreviewRequest(String payload) {}
    public record PreviewResponse(UUID ownerParticipantId,UUID qrKeyId,String payloadHash,String owner,String recipient,String kind,Long amountMinor,String currency,String reference) {}
}
