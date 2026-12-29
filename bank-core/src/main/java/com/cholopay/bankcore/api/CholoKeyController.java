package com.cholopay.bankcore.api;

import com.cholopay.bankcore.service.CholoKeyService;
import com.cholopay.bankcore.service.QrInterbankNetworkClient;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@RestController
@RequestMapping("/v1")
public class CholoKeyController {
    private static final Logger log = LoggerFactory.getLogger(CholoKeyController.class);
    private final CholoKeyService service; private final QrInterbankNetworkClient qrNetwork; private final String participant; private final UUID participantUuid; private final UUID network; private final String bankToken; private final String qrOwnerClaimToken;
    public CholoKeyController(CholoKeyService service, QrInterbankNetworkClient qrNetwork,@Value("${cholopay.participant-id:}") String participant,@Value("${PARTICIPANT_UUID:}") String participantUuid,@Value("${NETWORK_ID:}") String network,@Value("${BANK_API_TOKEN:}") String bankToken,@Value("${QR_OWNER_CLAIM_TOKEN:}") String qrOwnerClaimToken){this.service=service;this.qrNetwork=qrNetwork;this.participant=participant;this.participantUuid=parse(participantUuid);this.network=parse(network);this.bankToken=bankToken;this.qrOwnerClaimToken=qrOwnerClaimToken;}
    private UUID parse(String value){try{return value==null||value.isBlank()?null:UUID.fromString(value);}catch(Exception e){return null;}}
    @PostMapping("/keys") public ResponseEntity<?> create(@RequestHeader(value="Authorization",required=false) String auth,@RequestHeader(value="Idempotency-Key",required=false) String idem,@RequestBody CreateRequest r){if(!configured())return problem(503,"configuration_missing","la configuración bancaria no está disponible"); if(auth==null||!auth.startsWith("Bearer ")||auth.length()<8)return problem(401,"unauthorized","la autorización del cliente no es válida"); if(r==null||r.accountId()==null||r.keyType()==null||r.keyValue()==null||idem==null||idem.isBlank())return problem(400,"invalid_request","la cuenta, clave e idempotencia son obligatorias"); try{return ResponseEntity.status(201).body(service.create(participant,participantUuid,network,customerToken(auth),r.accountId(),r.keyType(),r.keyValue(),r.accountKind(),idem));}catch(SecurityException e){return problem(401,"unauthorized","la autorización del cliente no es válida");}catch(IllegalArgumentException e){return problem(400,"invalid_request",e.getMessage());}catch(Exception e){return problem(409,"key_unavailable","la clave no está disponible");}}
    @GetMapping("/keys/{keyId}") public ResponseEntity<?> get(@RequestHeader(value="Authorization",required=false) String auth,@PathVariable UUID keyId){try{return ResponseEntity.ok(service.get(participant,participantUuid,customerToken(auth),keyId));}catch(SecurityException e){return problem(404,"key_not_found","la clave no está disponible");}catch(com.cholopay.bankcore.service.CholoKeyDirectoryClient.DirectoryException e){return problem(e.status==404?404:503,e.status==404?"key_not_found":"directory_unavailable",e.status==404?"la clave no está disponible":"el directorio no está disponible");}catch(Exception e){return problem(503,"directory_unavailable","el directorio no está disponible");}}
    @PostMapping("/keys/{keyId}/{action:suspend|block|delete}") public ResponseEntity<?> transition(@RequestHeader(value="Authorization",required=false) String auth,@RequestHeader(value="Idempotency-Key",required=false) String idem,@PathVariable UUID keyId,@PathVariable String action){if(idem==null||idem.isBlank())return problem(400,"idempotency_key_required","se requiere la clave de idempotencia");try{service.transition(participant,participantUuid,customerToken(auth),keyId,action,idem);return ResponseEntity.accepted().build();}catch(SecurityException e){return problem(404,"key_not_found","la clave no está disponible");}catch(Exception e){return problem(409,"key_transition_invalid","la transición de la clave no está disponible");}}
    @GetMapping("/keys/{keyId}/qr") public ResponseEntity<?> staticQr(@RequestHeader(value="Authorization",required=false) String auth,@PathVariable UUID keyId){try{return ResponseEntity.ok(new QrResponse(service.staticQr(participant,participantUuid,customerToken(auth),keyId),"synthetic"));}catch(SecurityException e){return problem(404,"key_not_found","la clave no está disponible");}catch(Exception e){return problem(409,"qr_unavailable","el QR no está disponible");}}
    @PostMapping("/keys/{keyId}/qr/dynamic") public ResponseEntity<?> dynamicQr(@RequestHeader(value="Authorization",required=false) String auth,@PathVariable UUID keyId,@RequestBody DynamicRequest r){try{return ResponseEntity.status(201).body(new QrResponse(service.dynamicQr(participant,participantUuid,customerToken(auth),keyId,r.amountMinor(),r.reference(),r.expiresAt()),"synthetic"));}catch(SecurityException e){return problem(404,"key_not_found","la clave no está disponible");}catch(Exception e){return problem(400,"invalid_qr","el QR dinámico no es válido");}}
    @PostMapping("/qr/verify") public ResponseEntity<?> verify(@RequestBody VerifyRequest r){var result=service.verifyQr(r==null?null:r.payload());return result.accepted()?ResponseEntity.ok(result):problem(409,result.reason(),result.reason().equals("payload_expirado")?"el QR dinámico expiró":"el QR dinámico ya fue utilizado");}
    @PostMapping("/qr/owner-claims")
    public ResponseEntity<?> ownerClaim(@RequestHeader(value="Authorization",required=false) String auth,@RequestBody OwnerClaimRequest request) {
        if (qrOwnerClaimToken==null || qrOwnerClaimToken.isBlank() || auth==null || !MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8),("Bearer "+qrOwnerClaimToken).getBytes(StandardCharsets.UTF_8))) return problem(401,"unauthorized","la autenticación del propietario QR no es válida");
        if (request==null) return problem(400,"invalid_request","el claim QR es obligatorio");
        try {
            CholoKeyService.OwnerClaim claim=service.claimOwnerQr(qrOwnerClaimToken,request.transferId(),request.destinationParticipantId(),request.destinationAccountId(),request.qrKeyId(),request.amountMinor(),request.currency(),request.qrKind(),request.qrPayloadHash(),request.qrPayloadId(),request.qrExpiresAt(),request.qrReference(),request.idempotencyKey());
            if ("REJECTED_TERMINAL_EVIDENCE".equals(claim.status())) {
                if (participantUuid==null || !participantUuid.equals(claim.destinationParticipantId()) || claim.decisionId()==null || claim.authorizationReference()==null)
                    return problem(503,"owner_rejection_unavailable","la decisión terminal del QR no está disponible");
                qrNetwork.ownerRejected(claim.transferId(),participantUuid,claim.decisionId(),claim.authorizationReference());
            }
            return ResponseEntity.accepted().body(claim);
        }
        catch (QrInterbankNetworkClient.NetworkException e) { return problem(503,"owner_rejection_unavailable","la evidencia terminal del QR no está disponible"); }
        catch (SecurityException e) { return problem(403,"owner_mismatch","el QR no pertenece al banco propietario"); }
        catch (IllegalStateException e) { return problem(409,"qr_unavailable",e.getMessage()); }
        catch (Exception e) { return problem(400,"invalid_request","el claim QR no es válido"); }
    }
    @PostMapping("/qr/payments")
    public ResponseEntity<?> payQr(@RequestHeader(value="Authorization",required=false) String auth,
                                   @RequestHeader(value="Idempotency-Key",required=false) String idempotencyKey,
                                   @RequestBody(required=false) PaymentRequest request) {
        if (!configured()) return problem(503,"configuration_missing","la configuración bancaria no está disponible");
        String customerToken;
        try { customerToken=customerToken(auth); }
        catch (SecurityException unauthorized) { return problem(401,"unauthorized","la autorización del cliente no es válida"); }
        if (idempotencyKey==null || idempotencyKey.isBlank()) return problem(400,"missing_idempotency_key","se requiere la clave de idempotencia");
        if (request==null || request.sourceAccountId()==null || request.payload()==null || request.payload().isBlank())
            return problem(400,"invalid_request","la cuenta de origen y el QR son obligatorios");
        if (request.amountMinor()!=null && request.amountMinor()<=0)
            return problem(400,"invalid_request","el importe debe ser positivo");
        try {
            var result=service.payQr(participant,participantUuid,network,customerToken,request.sourceAccountId(),request.payload(),request.amountMinor(),idempotencyKey);
            QrPaymentResponse response = new QrPaymentResponse(result.transferId(), result.journalId(), result.eventId(),
                    result.state(), result.amountMinor(), result.currency(), result.reference());
            return "COMPLETED".equals(result.state()) ? ResponseEntity.ok(response) : ResponseEntity.accepted().body(response);
        } catch (SecurityException unauthorized) { return problem(401,"unauthorized","la autorización del cliente no es válida"); }
          catch (CholoKeyService.PaymentException rejected) { return problem(rejected.status(),rejected.code(),rejected.getMessage()); }
          catch (com.cholopay.bankcore.service.CholoKeyDirectoryClient.DirectoryException unavailable) {
              return unavailable.status==404 ? problem(409,"qr_unavailable","la clave receptora no está disponible")
                      : problem(503,"directory_unavailable","el directorio CholoKey no está disponible");
          } catch (org.springframework.dao.DataAccessException unavailable) { return problem(503,"storage_unavailable","el pago QR no está disponible"); }
            catch (IllegalArgumentException invalid) { return problem(400,"invalid_request",invalid.getMessage()); }
            catch (IllegalStateException unavailable) {
                log.error("QR payment failed with an unavailable state", unavailable);
                return problem(503,"payment_unavailable","el pago QR no está disponible");
            }
    }
    private boolean configured(){return participant!=null&&!participant.isBlank()&&participantUuid!=null&&network!=null&&bankToken!=null&&!bankToken.isBlank();}
    private String token(String auth){if(auth==null||!auth.startsWith("Bearer ")||auth.length()<8)throw new SecurityException();return auth.substring(7);}
    private String customerToken(String auth){String token=token(auth);if(token.equals(bankToken))throw new SecurityException();return token;}
    private ResponseEntity<Problem> problem(int status,String code,String detail){return ResponseEntity.status(status).contentType(MediaType.valueOf("application/problem+json")).body(new Problem("https://api.cholopay.dev/problems/"+code,"Solicitud no válida",status,detail,code));}
    public record CreateRequest(UUID accountId,String keyType,String keyValue,String accountKind){} public record DynamicRequest(long amountMinor,String reference,Instant expiresAt){} public record VerifyRequest(String payload){} public record QrResponse(String payload,String environment){}
    public record OwnerClaimRequest(@JsonProperty("transfer_id") UUID transferId,@JsonProperty("idempotency_key") String idempotencyKey,
                                    @JsonProperty("destination_participant_id") UUID destinationParticipantId,@JsonProperty("destination_account_id") UUID destinationAccountId,@JsonProperty("qr_key_id") UUID qrKeyId,
                                    @JsonProperty("amount_minor") long amountMinor,String currency,@JsonProperty("qr_kind") String qrKind,
                                    @JsonProperty("qr_payload_hash") String qrPayloadHash,@JsonProperty("qr_payload_id") UUID qrPayloadId,
                                    @JsonProperty("qr_expires_at") Instant qrExpiresAt,@JsonProperty("qr_reference") String qrReference) {}
    public record PaymentRequest(@JsonProperty("source_account_id") @JsonAlias("sourceAccountId") UUID sourceAccountId,
                                 String payload,
                                 @JsonProperty("amount_minor") @JsonAlias("amountMinor") Long amountMinor) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record QrPaymentResponse(@JsonProperty("transfer_id") UUID transferId,
                                    @JsonProperty("journal_id") UUID journalId,
                                    @JsonProperty("event_id") UUID eventId,
                                    String state,
                                    @JsonProperty("amount_minor") long amountMinor,
                                    String currency, String reference) {}
    public record Problem(String type,String title,int status,String detail,String code){}
}
