-- DRM restriction for the two HDCP level getters.
--
-- They return an int, and an int cannot be null: the framework's own "unknown" value is the answer a
-- device without HDCP reports. Deprecated from API 30 in favour of getPropertyString("hdcpLevel") and
-- getPropertyString("maxHdcpLevel"), which the getPropertyString hook already covers.

-- The usage report reads the second and third return values with checkjstring, so the old and new
-- values have to be handed over as strings: a boolean or a number there raises "bad argument: string
-- expected" from inside XReport.usage, after the value has already been replaced. nil stays nil, which
-- the report reads as "no value".
local function shown(value)
    if value == nil then
        return nil
    end
    if type(value) == "userdata" or type(value) == "table" then
        return "bytes"
    end
    return tostring(value)
end

function after(hook, param)
    local res = param:getResult()
    if res == nil or res == -1 then
        return false
    end

    param:setResult(-1)
    return true, shown(res), "-1"
end
