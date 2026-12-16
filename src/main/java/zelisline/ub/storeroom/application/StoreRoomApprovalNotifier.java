package zelisline.ub.storeroom.application;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.notifications.NotificationTypes;
import zelisline.ub.notifications.application.NotificationService;
import zelisline.ub.storeroom.domain.StoreRoomMovement;

/**
 * Tells the people who can approve a large store-room take-out that one is waiting.
 * In-app bell delivery is still a push when the device is registered; the same row
 * is what the web bell reads.
 */
@Service
@RequiredArgsConstructor
public class StoreRoomApprovalNotifier {

    private static final String APPROVE_PERMISSION = "inventory.write";
    private static final String ACTION_URL = "/store";

    private final NotificationService notificationService;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    public void notifyPending(
            String businessId,
            StoreRoomMovement movement,
            String itemName,
            String actorId
    ) {
        if (movement == null || movement.getId() == null) {
            return;
        }
        List<String> approverIds = userRepository.findIdsWithPermission(businessId, APPROVE_PERMISSION);
        if (approverIds.isEmpty()) {
            return;
        }
        String actorName = actorId == null
                ? "Someone"
                : userRepository.findById(actorId)
                        .filter(user -> businessId.equals(user.getBusinessId()))
                        .map(User::getName)
                        .filter(name -> name != null && !name.isBlank())
                        .orElse("Someone");
        String quantity = movement.getQuantity() == null
                ? "0"
                : movement.getQuantity().stripTrailingZeros().toPlainString();
        String name = itemName == null || itemName.isBlank() ? "an item" : itemName;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", "Store room take-out needs approval");
        payload.put("body", actorName + " took " + quantity + " × " + name + ". Approve or turn it down.");
        payload.put("actionUrl", ACTION_URL);
        payload.put("movementId", movement.getId());
        payload.put("storeItemId", movement.getStoreItemId());
        payload.put("quantity", quantity);
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not build the store room approval notification", e);
        }

        for (String userId : approverIds) {
            if (userId == null || userId.equals(actorId)) {
                continue;
            }
            notificationService.tryInsertDedupeForUser(
                    businessId,
                    userId,
                    NotificationTypes.STORE_ROOM_APPROVAL_REQUESTED,
                    NotificationTypes.STORE_ROOM_APPROVAL_REQUESTED + ":" + movement.getId() + ":" + userId,
                    payloadJson);
        }
    }
}
