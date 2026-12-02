package cn.raincheck.android.data

import cn.raincheck.core.AuthSpec
import cn.raincheck.core.Edition
import cn.raincheck.core.EndpointSpec
import cn.raincheck.core.ProtocolProfile
import cn.raincheck.core.QrSpec
import cn.raincheck.core.ResultSpec
import cn.raincheck.core.StrategySpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `assets/protocol_profile.json` 读取或解析异常时的内置完整兜底配置。
 *
 * 与仓库 `protocol/profile.json` 保持 100% 字段与端点一致（含 7 站点、21 端点、6 策略、
 * `qr` 白名单及 `result` 双字段兼容规则），保证即使资源损坏也绝不退化安全边界。
 */
internal object FallbackProfile {

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36"

    private fun body(vararg pairs: Pair<String, Any>): JsonObject = buildJsonObject {
        pairs.forEach { (key, value) ->
            when (value) {
                is Int -> put(key, value)
                is Long -> put(key, value)
                is Boolean -> put(key, value)
                else -> put(key, value.toString())
            }
        }
    }

    fun build(): ProtocolProfile = ProtocolProfile(
        version = 1,
        name = "yuketang-fallback",
        updatedAt = "2026-11-24",
        defaultEdition = "www",
        editions = listOf(
            Edition.WWW,
            Edition.PRO,
            Edition.TSINGHUA,
            Edition.CHANGJIANG,
            Edition.HUANGHE,
            Edition.XUETANGX,
            Edition.MOCK,
        ),
        headers = linkedMapOf(
            "xtbz" to "ykt",
            "X-Client" to "web",
            "Accept" to "application/json, text/plain, */*",
        ),
        userAgent = USER_AGENT,
        auth = AuthSpec(
            bearerHeader = "Authorization",
            bearerPrefix = "Bearer ",
            cookieNames = listOf("sessionid", "csrftoken"),
            csrfCookie = "csrftoken",
            csrfHeader = "X-CSRFToken",
            tokenResponseHeaders = listOf("set-auth", "authorization"),
        ),
        endpoints = linkedMapOf(
            "me" to EndpointSpec(
                method = "GET",
                path = "/api/v3/user/basic-info",
                auth = true,
            ),
            "loginPre" to EndpointSpec(
                method = "GET",
                path = "/api/v3/user/login/pre-info",
                auth = false,
                note = "外部桌面端脚本推断，未经实网抓包验证",
            ),
            "loginWait" to EndpointSpec(
                method = "POST",
                path = "/api/v3/user/login/wait-for-scan",
                body = body("token" to "{loginToken}"),
                auth = false,
                note = "外部桌面端脚本推断，未经实网抓包验证",
            ),
            "loginPoll" to EndpointSpec(
                method = "POST",
                path = "/api/v3/user/login",
                body = body("token" to "{loginToken}"),
                auth = false,
                note = "外部桌面端脚本推断，未经实网抓包验证",
            ),
            "loginCode" to EndpointSpec(
                method = "POST",
                path = "/api/v3/user/login/login-with-code",
                body = body("token" to "{loginToken}", "code" to "{code}"),
                auth = false,
                note = "外部桌面端脚本推断，未经实网抓包验证",
            ),
            "phoneSendSms" to EndpointSpec(
                method = "POST",
                path = "/pc/login/send_sms_login_code/",
                body = body(
                    "mobile" to "{mobile}",
                    "login" to true,
                    "ticket" to "{ticket}",
                    "randstr" to "{randstr}",
                    "hcaptcha_token" to "{hcaptchaToken}",
                ),
                auth = false,
                note = "雨课堂 Web PC 端发送短信验证码接口（保留末尾斜杠；IPA 1.3.6 移动端对应 /api/v3/user/code/send）",
            ),
            "phoneVerifyLogin" to EndpointSpec(
                method = "POST",
                path = "/pc/login/verify_pwd_login/",
                body = body(
                    "type" to "PC",
                    "name" to "{mobile}",
                    "pwd" to "{code}",
                ),
                auth = false,
                note = "雨课堂 Web PC 端手机号+短信验证码登录接口（保留末尾斜杠，Set-Cookie 下发 sessionid/csrftoken；IPA 1.3.6 移动端对应 /api/v3/user/login/app）",
            ),
            "activeLesson" to EndpointSpec(
                method = "GET",
                path = "/api/v3/classroom/on-lesson-upcoming-exam",
                auth = true,
            ),
            "checkinList" to EndpointSpec(
                method = "POST",
                path = "/api/v3/lesson/checkin-list",
                body = body("lesson_id" to "{lessonId}", "page" to 0, "limit" to 20),
                auth = true,
                note = "IPA 实证属教师端 remote_control POST 接口（postSignList），非学生端 GET",
            ),
            "checkinDetail" to EndpointSpec(
                method = "POST",
                path = "/api/v3/lesson/checkin/detail",
                body = body("lesson_id" to "{lessonId}", "checkin_id" to "{checkinId}"),
                auth = true,
                note = "IPA 实证属教师端 remote_control POST 接口（postSignDetail），非学生端 GET",
            ),
            "lessonBasic" to EndpointSpec(
                method = "GET",
                path = "/api/v3/lesson/basic-info",
                query = linkedMapOf("lesson_id" to "{lessonId}"),
                auth = true,
                note = "IPA 实证查询参数名为 lesson_id",
            ),
            "qrVerify" to EndpointSpec(
                method = "POST",
                path = "/api/v3/mini-program/qr-code/verify",
                body = body("qrContent" to "{qrRaw}", "qrTime" to "{qrTime}"),
                auth = true,
                note = "实网抓包实证：动态二维码核验第一步，提交原始二维码 URL 与毫秒时间戳换取服务端签发的 lessonId 与短效 ticket",
                headers = linkedMapOf("X-Client" to "miniprogram"),
            ),
            "checkinVerifiedTicket" to EndpointSpec(
                method = "POST",
                path = "/api/v3/lesson/checkin",
                body = body("source" to 1, "lessonId" to "{lessonId}", "ticket" to "{ticket}"),
                auth = true,
                note = "实网抓包实证：动态二维码签到第二步，携带 qr-code/verify 签发的短效 ticket 与 source=1 提交课堂签到",
                headers = linkedMapOf("X-Client" to "miniprogram"),
            ),
            "appScan" to EndpointSpec(
                method = "POST",
                path = "/api/v3/app/scan",
                body = body("url" to "{qrRaw}"),
                auth = true,
                note = "IPA 1.3.6 ARM64 实证：官方扫码第一步，提交原始二维码字符串由服务端校验动态签名并返回 data.type/data.value",
                headers = linkedMapOf("x-client" to "app"),
            ),
            "checkinAppScan" to EndpointSpec(
                method = "POST",
                path = "/api/v3/lesson/checkin",
                body = body("source" to 21, "lessonId" to "{lessonId}", "joinIfNotIn" to true),
                auth = true,
                note = "IPA 1.3.6 ARM64 实证：HmsScanPage._postLessonCheckin 第二步，携带 source=21 与 joinIfNotIn=true",
                headers = linkedMapOf("x-client" to "app"),
            ),
            "checkinTicket" to EndpointSpec(
                method = "POST",
                path = "/api/v3/lesson/checkin",
                body = body(
                    "lessonId" to "{lessonId}",
                    "source" to "{source}",
                    "ticket" to "{c}",
                    "t" to "{t}",
                    "s" to "{s}",
                ),
                auth = true,
                note = "路径获 IPA 实证；source/ticket/t/s 请求体由外部桌面端脚本推断",
            ),
            "checkinDesktop" to EndpointSpec(
                method = "POST",
                path = "/api/v3/lesson/checkin",
                body = body("lessonId" to "{lessonId}", "source" to 1),
                auth = true,
            ),
            "checkinWeb" to EndpointSpec(
                method = "POST",
                path = "/api/lesson/web_check_in",
                body = body("lessonId" to "{lessonId}", "source" to 1),
                auth = true,
            ),
            "locationEligibility" to EndpointSpec(
                method = "GET",
                path = "/api/v3/lesson/location-checkin/eligibility",
                query = linkedMapOf("lessonId" to "{lessonId}"),
                auth = true,
                note = "学生端定位签到资格查询（需登录态，尚未接入自动签到引擎）",
            ),
            "locationPreview" to EndpointSpec(
                method = "GET",
                path = "/api/v3/lesson/location-checkin/preview",
                query = linkedMapOf("lessonId" to "{lessonId}"),
                auth = true,
                note = "学生端定位签到预览（尚未接入自动签到引擎）",
            ),
            "locationSession" to EndpointSpec(
                method = "POST",
                path = "/api/v3/lesson/location-checkin/session",
                body = body("lessonId" to "{lessonId}"),
                auth = true,
                note = "IPA 实证属教师端创建定位签到会话接口（非学生端流程）",
            ),
            "locationUpdateSession" to EndpointSpec(
                method = "POST",
                path = "/api/v3/location-checkin/update-session",
                body = body("lessonId" to "{lessonId}"),
                auth = true,
                note = "IPA 实证教师端更新定位签到会话接口（路径不含 /lesson/，非学生端流程）",
            ),
            "locationSubmit" to EndpointSpec(
                method = "POST",
                path = "/api/v3/lesson/location-checkin/submit",
                body = body(
                    "lessonId" to "{lessonId}",
                    "latitude" to "{latitude}",
                    "longitude" to "{longitude}",
                    "accuracy" to "{accuracy}",
                ),
                auth = true,
                note = "学生端定位签到提交（尚未接入自动签到引擎）",
            ),
        ),
        strategies = listOf(
            StrategySpec(
                id = "DYN_TICKET_14",
                endpoint = "checkinTicket",
                appliesTo = listOf("DYNAMIC_CHECKIN"),
                requires = listOf("lessonId", "c"),
                vars = body("source" to 14),
                note = "PC/桌面端来源，公开实现里成功率最高（待实网验证）",
            ),
            StrategySpec(
                id = "DYN_TICKET_5",
                endpoint = "checkinTicket",
                appliesTo = listOf("DYNAMIC_CHECKIN"),
                requires = listOf("lessonId", "c"),
                vars = body("source" to 5),
                note = "小程序来源，部分校区只认这个（待实网验证）",
            ),
            StrategySpec(
                id = "LESSON_DESKTOP",
                endpoint = "checkinDesktop",
                appliesTo = listOf("DYNAMIC_CHECKIN", "LESSON_ONLY", "UNKNOWN"),
                requires = listOf("lessonId"),
                note = "静态码/课堂级签到，只要 lessonId",
            ),
            StrategySpec(
                id = "LESSON_WEB",
                endpoint = "checkinWeb",
                appliesTo = listOf("LESSON_ONLY", "UNKNOWN"),
                requires = listOf("lessonId"),
                note = "网页端兜底",
            ),
            StrategySpec(
                id = "QR_URL_POST",
                endpoint = null,
                appliesTo = listOf("DYNAMIC_CHECKIN"),
                requires = listOf("c"),
                note = "仅允许同源或白名单域名直接把二维码 URL POST 一次",
            ),
            StrategySpec(
                id = "QR_URL_GET",
                endpoint = null,
                appliesTo = listOf("DYNAMIC_CHECKIN"),
                requires = listOf("c"),
                note = "仅允许同源或白名单域名把二维码 URL 原样 GET",
            ),
        ),
        qr = QrSpec(
            dynamicKeys = listOf("c", "t", "s"),
            lessonKeys = listOf("lessonId", "lesson_id", "lessonid", "lid"),
            classroomKeys = listOf("classroomId", "classroom_id", "classroomid", "cid"),
            checkinKeys = listOf("checkinId", "checkin_id", "signId", "sign_id"),
            loginPathHints = listOf("login", "qrcode", "scan", "qrconnect"),
            schemes = listOf("https", "http", "app", "yuketang", "ykt", "rainclassroom"),
            allowedUrlHosts = listOf(
                "www.yuketang.cn",
                "pro.yuketang.cn",
                "changjiang.yuketang.cn",
                "huanghe.yuketang.cn",
                "www.xuetangx.com",
                "127.0.0.1:8787",
            ),
        ),
        result = ResultSpec(
            codeField = "code",
            altCodeKeys = listOf("errcode", "error_code", "status_code"),
            okCodes = listOf(0),
            messageFields = listOf("msg", "message"),
            altMessageKeys = listOf("errmsg", "errormsg", "detail", "error"),
            alreadyKeywords = listOf("已签到", "已经签到", "重复签到", "已参与"),
            authKeywords = listOf("登录", "登陆", "未授权", "身份", "token", "会话", "unauthorized", "unauthenticated"),
            expiredKeywords = listOf(
                "失效",
                "过期",
                "不存在",
                "二维码已",
                "dynamic qr check in refused",
                "qr code expired",
                "expired",
            ),
            retryHttpStatus = listOf(408, 425, 429, 500, 502, 503, 504),
        ),
    )
}
