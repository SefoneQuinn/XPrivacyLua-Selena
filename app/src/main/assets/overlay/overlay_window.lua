-- Overlay restriction.
--
-- The decision is made in Java (x/hook/inlined/WindowManagerHooks): it has to read
-- WindowManager.LayoutParams.type, compare it to the system overlay types, and block a void method.
-- This script exists only so the definitions are ordinary, assignable hooks; if the inlined lane ever
-- fails to attach, the hook does nothing rather than blocking every window an app opens.

function before(hook, param)
    return false
end

function after(hook, param)
    return false
end
