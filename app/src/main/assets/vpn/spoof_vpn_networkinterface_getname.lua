function after(hook, param)
    local ret = param:getResult()
    if ret == nil then
        return false
    end

    local context = param:getApplicationContext()
    local selfcall = param:getValue('VD.VPN.selfCall.name.' .. param:getPackageName(), context)

    if selfcall ~= nil and selfcall == '1' then
        return false
    end

    -- This script serves two hooks:
    --   NetworkInterface.getName()     -> result is the interface name (a string)
    --   NetworkInterface.getByName(s)  -> result is a NetworkInterface object (userdata)
    -- The old code called string.find(result) unconditionally, which raised
    -- "bad argument: string expected, got userdata" on every getByName call.
    local function isVpnName(value)
        if type(value) ~= 'string' then
            return false
        end
        return value:find("^tun%d*$") ~= nil
            or value:find("^pptp%d*$") ~= nil
            or value:find("^ppp%d*$") ~= nil
    end

    if type(ret) == 'string' then
        if isVpnName(ret) then
            log("VPN Interface Spoofing...")
            param:setResult("dummy1")
            return true, ret, "dummy1"
        end
        return false
    end

    -- Object result: match on the interface that was asked for instead of calling
    -- getName()/toString() on it, which are hooked themselves and would re-enter.
    local requested = param:getArgument(0)
    if isVpnName(requested) then
        log("VPN Interface Spoofing, getByName(" .. requested .. ") hidden...")
        param:setResult(nil)
        return true, requested, nil
    end

    return false
end
