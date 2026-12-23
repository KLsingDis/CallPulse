package com.example.callcounter.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportClientTest {

    @Test
    fun `parseServerResponse succeeds when synced without errors`() {
        val result = ReportClient.parseServerResponse(
            200,
            """{"success":true,"synced":1,"unmatched":[],"errors":[]}"""
        )
        assertTrue(result.success)
    }

    @Test
    fun `parseServerResponse fails when account is unmatched`() {
        val result = ReportClient.parseServerResponse(
            200,
            """{"success":true,"synced":0,"unmatched":["13800138000"],"errors":[]}"""
        )
        assertFalse(result.success)
        assertTrue(result.message.contains("13800138000"))
    }

    @Test
    fun `parseServerResponse fails when errors array is non-empty`() {
        val result = ReportClient.parseServerResponse(
            200,
            """{"success":true,"synced":0,"unmatched":[],"errors":[{"index":0,"error":"日期格式应为 YYYY-MM-DD"}]}"""
        )
        assertFalse(result.success)
        assertTrue(result.message.contains("日期格式应为 YYYY-MM-DD"))
    }

    @Test
    fun `parseServerResponse stays compatible with plain ok response`() {
        val result = ReportClient.parseServerResponse(200, "ok")
        assertTrue(result.success)
    }

    @Test
    fun `parseBindResponse parses account and slots`() {
        val result = ReportClient.parseBindResponse(
            200,
            """
            {
              "success": true,
              "account": {
                "username": "13800138000",
                "display_name": "张三",
                "store_name": "A店"
              },
              "config": {
                "slots": ["11:00", "15:00", "18:00"],
                "work_start": "09:30",
                "work_end": "18:30",
                "only_work_hours": true
              }
            }
            """.trimIndent()
        )
        assertTrue(result.success)
        assertTrue(result.username == "13800138000")
        assertTrue(result.displayName == "张三")
        assertTrue(result.storeName == "A店")
        assertTrue(result.slots == listOf("11:00", "15:00", "18:00"))
    }

    @Test
    fun `parseBindResponse parses role fields and keeps old server compatible`() {
        val withRole = ReportClient.parseBindResponse(
            200,
            """
            {
              "success": true,
              "account": {
                "username": "13800138001",
                "display_name": "李店长",
                "store_name": "人民路店",
                "role": "operations",
                "role_label": "店长"
              },
              "config": { "slots": ["11:00", "15:00", "18:00"] }
            }
            """.trimIndent()
        )
        assertTrue(withRole.success)
        assertTrue(withRole.role == "operations")
        assertTrue(withRole.roleLabel == "店长")

        val oldServer = ReportClient.parseBindResponse(
            200,
            """{"success":true,"account":{"username":"13800138000","display_name":"张三"},"config":{}}"""
        )
        assertTrue(oldServer.success)
        assertTrue(oldServer.role.isEmpty())
        assertTrue(oldServer.roleLabel.isEmpty())
    }

    @Test
    fun `parseScopeOverviewResponse parses store summary and members`() {
        val result = ReportClient.parseScopeOverviewResponse(
            200,
            """
            {
              "success": true,
              "date": "2026-12-19",
              "role": "operations",
              "role_label": "店长",
              "scope": {
                "kind": "store",
                "label": "人民路店",
                "member_count": 3,
                "notice_code": ""
              },
              "summary": {
                "total_call_outgoing": 98,
                "total_call_incoming": 11,
                "total_aunt_share": 13,
                "staff_total": 3,
                "reported_total": 2,
                "missing_total": 1
              },
              "members": [
                {
                  "display_name": "王芳",
                  "is_me": false,
                  "call_outgoing": 86,
                  "call_incoming": 9,
                  "reported": true,
                  "updated_at": "2026-12-19 18:05",
                  "aunt_share_count": 4
                },
                {
                  "display_name": "孙悦",
                  "is_me": false,
                  "call_outgoing": 0,
                  "call_incoming": 0,
                  "reported": false,
                  "updated_at": "",
                  "aunt_share_count": 1
                }
              ],
              "missing_names": ["孙悦"],
              "server_time": "2026-12-19 18:06:12"
            }
            """.trimIndent()
        )
        assertTrue(result.success)
        val overview = result.overview
        assertTrue(overview != null)
        assertTrue(overview!!.date == "2026-12-19")
        assertTrue(overview.role == "operations")
        assertTrue(overview.scopeKind == "store")
        assertTrue(overview.scopeLabel == "人民路店")
        assertTrue(overview.totalCallOutgoing == 98)
        assertTrue(overview.totalCallIncoming == 11)
        assertTrue(overview.totalAuntShare == 13)
        assertTrue(overview.staffTotal == 3)
        assertTrue(overview.reportedTotal == 2)
        assertTrue(overview.missingTotal == 1)
        assertTrue(overview.missingNames == listOf("孙悦"))
        assertTrue(overview.members.size == 2)
        assertTrue(overview.members[0].displayName == "王芳")
        assertTrue(overview.members[0].reported)
        assertTrue(overview.members[0].callOutgoing == 86)
        assertTrue(overview.members[0].auntShareCount == 4)
        assertTrue(!overview.members[1].reported)
        assertTrue(overview.members[1].auntShareCount == 1)
        assertTrue(result.rawResponse.isNotBlank())
    }

    @Test
    fun `parseScopeOverviewResponse defaults share fields for older server`() {
        val result = ReportClient.parseScopeOverviewResponse(
            200,
            """
            {
              "success": true,
              "date": "2026-12-19",
              "role": "operations",
              "role_label": "店长",
              "scope": { "kind": "store", "label": "A店", "member_count": 1, "notice_code": "" },
              "summary": {
                "total_call_outgoing": 10,
                "total_call_incoming": 1,
                "staff_total": 1,
                "reported_total": 1,
                "missing_total": 0
              },
              "members": [
                {
                  "display_name": "张三",
                  "is_me": true,
                  "call_outgoing": 10,
                  "call_incoming": 1,
                  "reported": true,
                  "updated_at": "2026-12-19 18:00"
                }
              ],
              "missing_names": []
            }
            """.trimIndent()
        )
        assertTrue(result.success)
        assertTrue(result.overview?.totalAuntShare == 0)
        assertTrue(result.overview?.members?.first()?.auntShareCount == 0)
    }

    @Test
    fun `parseScopeOverviewResponse maps token and account errors`() {
        val invalid = ReportClient.parseScopeOverviewResponse(
            401,
            """{"success":false,"code":"DEVICE_TOKEN_INVALID","error":"设备凭证无效或已吊销，请重新绑定"}"""
        )
        assertFalse(invalid.success)
        assertTrue(invalid.code == "DEVICE_TOKEN_INVALID")
        assertTrue(invalid.message.contains("重新绑定"))

        val disabled = ReportClient.parseScopeOverviewResponse(
            403,
            """{"success":false,"code":"ACCOUNT_DISABLED","error":"账号已停用，请联系管理员"}"""
        )
        assertFalse(disabled.success)
        assertTrue(disabled.code == "ACCOUNT_DISABLED")

        val badJson = ReportClient.parseScopeOverviewResponse(200, "not-json")
        assertFalse(badJson.success)
        assertTrue(badJson.code == "INVALID_RESPONSE")
    }

    @Test
    fun `parseBindResponse surfaces phone unbound error`() {
        val result = ReportClient.parseBindResponse(
            404,
            """{"success":false,"code":"PHONE_UNBOUND","error":"未找到手机号对应的账号"}"""
        )
        assertFalse(result.success)
        assertTrue(result.code == "PHONE_UNBOUND")
        assertTrue(result.message.contains("未找到手机号"))
    }

    @Test
    fun `parseTodayResponse rejects non today date code`() {
        val result = ReportClient.parseTodayResponse(
            400,
            """{"success":false,"code":"DATE_NOT_TODAY","error":"只接受今日数据"}"""
        )
        assertFalse(result.success)
        assertTrue(result.code == "DATE_NOT_TODAY")
    }

    @Test
    fun `parseTodayResponse accepts success`() {
        val result = ReportClient.parseTodayResponse(
            200,
            """{"success":true,"synced":1,"slot":"11:00"}"""
        )
        assertTrue(result.success)
    }

    @Test
    fun `parseBindResponse parses app update metadata and defaults onlyWorkHours to false`() {
        val result = ReportClient.parseBindResponse(
            200,
            """
            {
              "success": true,
              "account": {"username": "13800138000", "display_name": "张三"},
              "config": {"slots": ["11:00", "15:00", "18:00"]},
              "app_update": {
                "latest_version": "2.2.0",
                "latest_version_code": 18,
                "min_version": "2.1.0",
                "min_version_code": 15,
                "download_url": "https://gitee.com/klsing/call-pulse/releases/v2.2.0",
                "apk_sha256": "f80ac247310ebda75143b60e8d66f51dfbe8229b2e93d38feae2030afaf6806f",
                "release_notes": "全天统计"
              }
            }
            """.trimIndent()
        )
        assertTrue(result.success)
        assertFalse(result.onlyWorkHours)
        assertTrue(result.appUpdate?.latestVersionCode == 18)
        assertTrue(result.appUpdate?.minVersionCode == 15)
        assertTrue(result.appUpdate?.latestVersion == "2.2.0")
        assertTrue(
            result.appUpdate?.apkSha256 ==
                "f80ac247310ebda75143b60e8d66f51dfbe8229b2e93d38feae2030afaf6806f"
        )
    }

    @Test
    fun `parseTodayResponse maps app update required error`() {
        val result = ReportClient.parseTodayResponse(
            426,
            """{"success":false,"code":"APP_UPDATE_REQUIRED","error":"请升级到最新版本"}"""
        )
        assertFalse(result.success)
        assertTrue(result.code == "APP_UPDATE_REQUIRED")
        assertTrue(result.message.contains("请升级到最新版本"))
    }

    @Test
    fun `allows only https or local debug urls`() {
        assertTrue(ReportClient.isAllowedUrl("https://www.jzpd.cloud"))
        assertTrue(ReportClient.isAllowedUrl("http://localhost:8000"))
        assertTrue(ReportClient.isAllowedUrl("http://127.0.0.1:8000"))
        assertTrue(ReportClient.isAllowedUrl("http://10.0.2.2:8000"))
        assertFalse(ReportClient.isAllowedUrl("http://example.com"))
        assertFalse(ReportClient.isAllowedUrl("http://192.168.1.10:8000"))
        assertFalse(ReportClient.isAllowedUrl("ftp://example.com"))
        assertFalse(ReportClient.isAllowedUrl(""))
    }
}
