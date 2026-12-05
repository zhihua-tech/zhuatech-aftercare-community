package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/** 附件先校验归属再读取正文。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ 商业授权或定制开发请微信添加微信号zhuatech或zhuatech2进行咨询。 */
class AttachmentDownloadOrderTest {
    final JdbcTemplate db = mock(JdbcTemplate.class);
    final Store store = spy(new Store(db));
    final Accounts accounts = mock(Accounts.class);
    final Business business = mock(Business.class);
    final HttpServletRequest request = mock(HttpServletRequest.class);
    final Store.User user = new Store.User("user", "tenant", "user", "测试", "ENGINEER", "supplier");
    final Store.Item order =
            new Store.Item(
                    "order", "orders", "测试", "CLOSED", "user", "supplier", 1, 1, 1, Map.of());
    final Api api = new Api(store, accounts, business, null, null, null, null);
    static final String METADATA =
            "SELECT record_id,name,mime FROM ac_attachment WHERE tenant=? AND id=?";
    static final String CONTENT =
            "SELECT content FROM ac_attachment WHERE tenant=? AND id=? AND record_id=?";

    void metadata() {
        when(accounts.auth(request)).thenReturn(user);
        when(db.queryForList(METADATA, "tenant", "file"))
                .thenReturn(
                        List.of(
                                Map.of(
                                        "record_id",
                                        "order",
                                        "name",
                                        "proof.pdf",
                                        "mime",
                                        "application/pdf")));
    }

    @Test
    void authorizedDownloadLoadsBodyExactlyOnceAfterParentAuthorization() {
        metadata();
        doReturn(order).when(store).find(user, "order");
        byte[] bytes = new byte[] {37, 80, 68, 70};
        when(db.queryForObject(CONTENT, byte[].class, "tenant", "file", "order")).thenReturn(bytes);
        var response = api.download(request, "file");
        assertArrayEquals(bytes, response.getBody());
        assertTrue(response.getHeaders().getFirst("Content-Disposition").startsWith("attachment;"));
        var sequence = inOrder(accounts, db, store, business);
        sequence.verify(accounts).auth(request);
        sequence.verify(db).queryForList(METADATA, "tenant", "file");
        sequence.verify(store).find(user, "order");
        sequence.verify(business).read(user, "orders");
        sequence.verify(db).queryForObject(CONTENT, byte[].class, "tenant", "file", "order");
        verifyNoMoreInteractions(db);
    }

    @Test
    void forbiddenParentNeverLoadsAttachmentBody() {
        metadata();
        doThrow(new ResponseStatusException(HttpStatus.NOT_FOUND)).when(store).find(user, "order");
        assertEquals(
                HttpStatus.NOT_FOUND,
                assertThrows(ResponseStatusException.class, () -> api.download(request, "file"))
                        .getStatusCode());
        verify(db).queryForList(METADATA, "tenant", "file");
        verifyNoMoreInteractions(db);
        verifyNoInteractions(business);
    }
}
