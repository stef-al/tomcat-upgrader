package io.github.tomcatupgrader.bytecode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ApiModelTest {

    private static ClassFile.MemberRef method(String owner, String name, String desc) {
        return ClassFile.MemberRef.of(owner, name, desc, true);
    }

    @Test
    void removedServletMethodsAreMissingIn101() {
        ApiModel m = ApiModel.forLine("10.1");
        assertEquals(ApiModel.Status.MISSING_MEMBER, m.check(method("jakarta/servlet/http/HttpServletRequest",
                "isRequestedSessionIdFromUrl", "()Z")));
        assertEquals(ApiModel.Status.OK, m.check(method("jakarta/servlet/http/HttpServletRequest",
                "isRequestedSessionIdFromURL", "()Z")));
        assertEquals(ApiModel.Status.MISSING_CLASS, m.checkClass("jakarta/servlet/SingleThreadModel"));
    }

    @Test
    void packagesTomcatDoesNotShipAreNotJudged() {
        ApiModel m = ApiModel.forLine("11.0");
        assertEquals(ApiModel.Status.NOT_API, m.checkClass("jakarta/servlet/jsp/jstl/core/LoopTagSupport"));
        assertEquals(ApiModel.Status.NOT_API, m.checkClass("com/example/Foo"));
    }

    @Test
    void inheritedMembersResolveThroughSupertypes() {
        ApiModel m = ApiModel.forLine("11.0");
        assertEquals(ApiModel.Status.OK, m.check(method("jakarta/servlet/http/HttpServletRequestWrapper",
                "getParameter", "(Ljava/lang/String;)Ljava/lang/String;")));
    }
}
