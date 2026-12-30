-- DRM restriction for MediaDrm.getPropertyByteArray, with one exception.
--
-- "deviceUniqueId" is an identifier, not a capability: the ID.Unique group already fakes it from the
-- unique.drm.id setting. Nulling it here would make the two hooks fight over the same call and let the
-- hook order decide the answer, so this one steps aside and says so in its description.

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
    local arg = param:getArgument(0)
    if arg == "deviceUniqueId" then
        return false
    end

    local res = param:getResult()
    if res == nil then
        return false
    end

    param:setResult(nil)
    return true, shown(res), nil
end
