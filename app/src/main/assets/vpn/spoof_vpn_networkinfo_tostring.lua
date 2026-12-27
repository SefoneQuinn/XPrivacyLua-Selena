-- VPN/NetworkInfo.toString
--
-- This script was referenced by vpn/hooks.json but the file did not exist, so the hook
-- compiled to a null Prototype and every NetworkInfo.toString() call threw a
-- NullPointerException inside luaj - crashing the calling app.
--
-- NetworkInfo.toString() renders the interface type, e.g.
--   [type: VPN[], state: CONNECTED/CONNECTED, reason: (unspecified), extra: , ...]
-- When the string gives away a VPN/tunnel interface it is replaced by an ordinary
-- Wi-Fi mobile-state string, mirroring spoof_vpn_networkinterface_tostring.lua.
function after(hook, param)
    local ret = param:getResult()
    if ret == nil or type(ret) ~= 'string' then
        return false
    end

    local lower = string.lower(ret)
    local looksVpn = string.find(lower, "type:%s*vpn") ~= nil
        or string.find(lower, "tun%d") ~= nil
        or string.find(lower, "pptp%d") ~= nil
        or string.find(lower, "ppp%d") ~= nil

    if not looksVpn then
        return false
    end

    local fake = "[type: WIFI[], state: CONNECTED/CONNECTED, reason: (unspecified), extra: , failover: false, available: true, roaming: false]"
    log("VPN NetworkInfo.toString Spoofing...")
    param:setResult(fake)
    return true, ret, fake
end
