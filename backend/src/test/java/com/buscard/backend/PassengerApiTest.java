package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants.Category;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PassengerApiTest extends ApiTestSupport {

    private static byte[] jpeg(int size) {
        byte[] b = new byte[size];
        b[0] = (byte) 0xFF;
        b[1] = (byte) 0xD8;
        b[2] = (byte) 0xFF;
        return b;
    }

    private Reply putPhoto(String user, long id, byte[] data) throws Exception {
        return put(user, "/api/passengers/" + id + "/photo",
                Map.of("photoBase64", Base64.getEncoder().encodeToString(data)));
    }

    /** Q2: máy bán vé truy cập hành khách qua phiên chủ thẻ trên một trong các thẻ của người đó. */
    private void asHolderOfPassenger(long passengerId, Category category) throws Exception {
        Card card = new Card(newCardId(), com.buscard.common.RsaKeys.generate1024(), passengerId);
        post(ADMIN, "/api/cards", cardBody(card.id(), card.publicKey(), category, passengerId)).expect(200);
        activate(card.id());
        asHolderOf(card, 0);
    }

    @Test
    void createFindAndUpdate() throws Exception {
        Reply created = post(ADMIN, "/api/passengers", passengerBody("Trần Thị Đặc Biệt", Category.STUDENT)).expect(200);
        long id = created.num("id");
        assertEquals("2001-05-20", created.text("dateOfBirth"));
        assertEquals("STUDENT", created.text("category"));
        assertFalse(created.at("hasPhoto").asBoolean());
        assertEquals(19, created.text("createdAt").length());

        // Q2: danh sách hành khách chỉ dành cho admin
        get(KIOSK, "/api/passengers?q=đặc biệt&page=0&size=10").expect(403);
        Reply found = get(ADMIN, "/api/passengers?q=đặc biệt&page=0&size=10").expect(200);
        assertEquals(1, found.num("total"));
        assertEquals(id, found.at("items").get(0).path("id").asLong());
        assertEquals(0, get(ADMIN, "/api/passengers?q=%25không-có%25").expect(200).num("total"));
        asHolderOfPassenger(id, Category.STUDENT);

        Map<String, Object> change = passengerBody("Trần Thị B", Category.STUDENT);
        change.put("phone", "0987654321");
        assertEquals("0987654321", put(KIOSK, "/api/passengers/" + id, change).expect(200).text("phone"));
        assertEquals("Trần Thị B", get(KIOSK, "/api/passengers/" + id).expect(200).text("fullName"));
        assertNotNull(audit("PASSENGER_UPDATE", String.valueOf(id)));
        get(ADMIN, "/api/passengers/999999").expect(404);
    }

    @Test
    void onlyAdminChangesCategory() throws Exception {
        long id = newPassenger("Lê C", Category.NORMAL);
        asHolderOfPassenger(id, Category.NORMAL);
        put(KIOSK, "/api/passengers/" + id, passengerBody("Lê C", Category.ELDERLY)).expect(403);
        assertEquals("NORMAL", get(ADMIN, "/api/passengers/" + id).text("category"));
        // bỏ trống đối tượng thì giữ đối tượng hiện tại
        assertEquals("NORMAL", put(KIOSK, "/api/passengers/" + id, passengerBody("Lê D", null)).expect(200)
                .text("category"));
        assertEquals("ELDERLY", put(ADMIN, "/api/passengers/" + id, passengerBody("Lê C", Category.ELDERLY))
                .expect(200).text("category"));
    }

    @Test
    void invalidDataIsRejected() throws Exception {
        for (Map<String, Object> bad : new Map[] {
                passengerBody(" ", Category.NORMAL), passengerBody("A", null), passengerBody("ễ".repeat(90), Category.NORMAL)}) {
            post(ADMIN, "/api/passengers", bad).expect(400);
        }
        Map<String, Object> badPhone = passengerBody("A", Category.NORMAL);
        badPhone.put("phone", "abc");
        post(ADMIN, "/api/passengers", badPhone).expect(400);
        Map<String, Object> future = passengerBody("A", Category.NORMAL);
        future.put("dateOfBirth", "2999-01-01");
        post(ADMIN, "/api/passengers", future).expect(400);
        Map<String, Object> badCategory = passengerBody("A", Category.NORMAL);
        badCategory.put("category", "VIP");
        post(ADMIN, "/api/passengers", badCategory).expect(400);
    }

    @Test
    void photoIsStoredPerPassengerAndValidated() throws Exception {
        long id = newPassenger("Ảnh A", Category.NORMAL);
        long other = newPassenger("Ảnh B", Category.NORMAL);
        asHolderOfPassenger(id, Category.NORMAL);
        get(KIOSK, "/api/passengers/" + id + "/photo").expect(404);
        byte[] photo = jpeg(8 * 1024);
        putPhoto(KIOSK, id, photo).expect(204);
        assertEquals(Base64.getEncoder().encodeToString(photo),
                get(ADMIN, "/api/passengers/" + id + "/photo").expect(200).text("photoBase64"));
        assertTrue(get(ADMIN, "/api/passengers/" + id).at("hasPhoto").asBoolean());
        // Q2: ảnh của hành khách khác nằm ngoài phạm vi phiên chủ thẻ này
        get(KIOSK, "/api/passengers/" + other + "/photo").expect(403);
        get(ADMIN, "/api/passengers/" + other + "/photo").expect(404);
        putPhoto(ADMIN, id, jpeg(100)).expect(204);

        putPhoto(ADMIN, id, jpeg(8 * 1024 + 1)).expect(400);
        putPhoto(ADMIN, id, new byte[100]).expect(400);
        put(ADMIN, "/api/passengers/" + id + "/photo", Map.of("photoBase64", "***")).expect(400);
        putPhoto(ADMIN, 999_999, jpeg(10)).expect(404);
        assertEquals(100, Base64.getDecoder().decode(
                get(ADMIN, "/api/passengers/" + id + "/photo").text("photoBase64")).length);
    }
}
