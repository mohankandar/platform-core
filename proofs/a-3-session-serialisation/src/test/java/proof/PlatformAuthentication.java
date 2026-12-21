package proof;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import java.util.Collection;
import java.util.List;

/**
 * The platform's own small principal, as section 7 of the sign-in design requires: who the person is (connection,
 * subject), for which customer, in which permanent groups. No token, no claims, no password. Roles are read per
 * request from the database, so none are kept here.
 */
public final class PlatformAuthentication implements Authentication {

    private final String connectionId;
    private final String subject;
    private final String tenantId;
    private final List<String> groupIds;
    private final long signedInAt;

    @JsonCreator
    public PlatformAuthentication(@JsonProperty("connectionId") String connectionId,
                                  @JsonProperty("subject") String subject,
                                  @JsonProperty("tenantId") String tenantId,
                                  @JsonProperty("groupIds") List<String> groupIds,
                                  @JsonProperty("signedInAt") long signedInAt) {
        this.connectionId = connectionId;
        this.subject = subject;
        this.tenantId = tenantId;
        // A plain ArrayList: the allow-list admits it, and List.of's internal classes are refused (seen in the proof).
        this.groupIds = new java.util.ArrayList<>(groupIds);
        this.signedInAt = signedInAt;
    }

    @JsonProperty("connectionId") public String connectionId() { return connectionId; }
    @JsonProperty("subject") public String subject() { return subject; }
    @JsonProperty("tenantId") public String tenantId() { return tenantId; }
    @JsonProperty("groupIds") public List<String> groupIds() { return java.util.Collections.unmodifiableList(groupIds); }
    @JsonProperty("signedInAt") public long signedInAt() { return signedInAt; }

    @JsonIgnore @Override public Collection<? extends GrantedAuthority> getAuthorities() { return List.of(); }
    @JsonIgnore @Override public Object getCredentials() { return null; }
    @JsonIgnore @Override public Object getDetails() { return null; }
    @JsonIgnore @Override public Object getPrincipal() { return this; }
    @JsonIgnore @Override public boolean isAuthenticated() { return true; }
    @Override public void setAuthenticated(boolean authenticated) {
        if (!authenticated) throw new IllegalArgumentException("a platform sign-in is always authenticated");
    }
    /** The person ID, which Spring Session indexes as the principal name (revocation by person). */
    @JsonIgnore @Override public String getName() { return connectionId + "|" + subject; }

    @Override public boolean equals(Object o) {
        return o instanceof PlatformAuthentication p && p.connectionId.equals(connectionId) && p.subject.equals(subject)
                && p.tenantId.equals(tenantId) && p.groupIds.equals(groupIds) && p.signedInAt == signedInAt;
    }
    @Override public int hashCode() { return getName().hashCode(); }
}
