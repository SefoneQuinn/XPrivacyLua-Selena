-- DRM restriction: the call happened, and produced nothing.
--
-- Null is the honest answer for a device with no DRM: there is no vendor, no version, no security
-- level, no key request, no licence. The return type is never a primitive here - the engine rejects a
-- null for those, so the int-valued getters use drm_hdcp_unknown instead.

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
    if res == nil then
        return false
    end

    param:setResult(nil)
    return true, shown(res), nil
end
