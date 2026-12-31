<img width="2560" height="1280" alt="1000636468" src="https://github.com/user-attachments/assets/da9e0de1-07a1-46d4-91f6-41ad020c61e3" />
## THIS PROJECT IS FORKED BY SELENA, THUS MENTIONS OF THE PREVIOUS MAINTAINER MAY STILL LINGER 

# XPL-EX-Selena
Privacy Provider Framework For Android 6.0 and above. <br>

<img width="540" height="98" alt="1000644485" src="https://github.com/user-attachments/assets/491680ba-f059-471c-a6bc-3848bb84a7f2" />



XPL-EX-Selena
------------
XPL-EX-Selena (XPrivacy Lua EX Selena) based on fork of XPL-EX which is a fork of original (XPrivacy Lua) by M66B will prevent most if not all Installed Applications on your Device from tracking and or Identifying you. You have the ability to Define your hook, Hook Definitions onto Applications and utilizing LUA Scripts to define the behaviour of the Hook allowing you to have Full Control over your Applications. **Powered by the Community it will forever remain Full Open Source (FOSS)**, Never bundled with Trackers, Analytics, or Advertisements lastly never ever needing to connect or to communicate to any Server.<br><br>

When Comparing with GrapheneOS like Projects, XPL-EX will give you more Anti Tracking Abilities. Say bye bye to Data Brokers, buying and Selling of useful user Data in their activities.
> Running such Tracking Applications Such as  [Fingerprint Pro](https://play.google.com/store/apps/details?id=com.fingerprintjs.android.fpjs_pro_demo&hl=en_US) will have a very high success Rate at tracking users on GOS and compared to other Solutions as well. XPL-EX was the first too achieve a Visitor Never Found result from FingerprintPro ensuring you are not to be tracked.

<br>

> * *Supports Android 6+ (Android Marshmellow+, SDK 23+)*, *Virtual / ThaiChi Supported (Rootless Solution Not Stable)*,  *Requires NO Internet Connection, No Logins*

<br>

💓 Motivation
------------

<details>
<summary>Click to See Motivation  </summary>
 Just wanted to carry on this Project with my own flavours that's about it. <br>
</details>

<br><br>
⬇️ Installation
------------

* Install [Magisk](https://www.xda-developers.com/how-to-install-magisk/) [Legacy]
* Install [Modern Magisk](https://github.com/topjohnwu/magisk/releases/)

* Android 6-7: download, install, and activate [Xposed](http://forum.xda-developers.com/xposed) [Legacy]
* Android 8.1-12: download, install, and activate [LSPosed](https://forum.xda-developers.com/t/lsposed-xposed-framework-8-0-11-0-edxposed-alternetive.4228973/)
* Android 8.1-17 download, install, and activate [Vector](https://github.com/JingMatrix/Vector/) [Modern Xposed] 
* Download, install, and activate [XPL-EX](https://github.com/SefoneQuinn/XPrivacyLua-Selena)

LSPosed/Vector: please make sure that any app you want to restrict is [in the 'scope'](https://github.com/LSPosed/LSPosed/wiki/How-to-use-it#install--activate-modules) of LSposed.
<br><br>
Targeted SDKs: 30,31,32,33,34,35,36
<details>

<summary style="font-size: 54px;"> 🔧Click here to See the Identifier Coverage</summary>

<br><br>These are the list of SOME of the Data that is and can be Spoofed via XPL-EX. Within each Item being Spoofed will also tell you at what Level the Hooks are at.<br>

- Android ID
    - Api Hook
        - Settings (Secure)
    - Cache Hook
        - Named Value Cache
    - IPC Hook
        - Content Resolver (Call + Query)
- Advertising ID (Google)
    - Api Hook
        - Constructor & "getId"
    - IPC Hook
        - Binder Proxy
- GSF ID (Google Services Framework ID)
    - IPC Hook
        - Content Resolver (query)
- AppSetId
    - Api Hook
        - Constructor & "getId"
    - IPC Hook
        - Binder "execTransact"
- DRM
    - Api Hook
        - MediaDRM
- Open Anonymous IDs (OAID) and (VAID, AAID, UDID)
    - Api Hook
        - Settings (Secure, System, Global) & MiuiSettings
        - KeyguardManager
    - IPC Hook
        - IdProviderImpl
        - Facebook
        - Amazon
        - Samsung
        - Asus
        - Lenovo
        - Xiaomi
- Boot ID (proc/sys/kernel/random/boot_id)
    - Api Hook
        - Libcore
        - Shell "exec" with "cat"
- Serial Numbers
    - Api Hook
        - build.prop Properties (shell & apis)
        - Build Field
- MAC Address, SSID, BSSID, IP Addresses (IPv4 & IPv6) and Network Info
    - Parcel and Constructor
- IMEI/MEID, SIM Serial, ICC ID, Phone Numbers (LAC & CID) (Currently Unavailable in the 1.5.3 Version)
    - Service Hook
- Time Stamps (File and Application Install & Update TimeStamps)
    - STAT (Shell & Apis)
    - File (Android & Java NIO)
- Sensors (Hide)
    - To Remove any mentions of Sensors with not even hardware Identifiers of Vendor ID, Or Sensor ID, Prefer to use [Zygisk Null](https://github.com/SefoneQuinn/ZygiskNull)
- @Legacy Mention [Sensor Disabler](https://github.com/wardellbagby/sensor-disabler)
- UUID Named Files with UUIDs
- Charging Cycles
- Boot Count



<br><br>Many More things as well not yet defined!!!<br><br>



To have a more Fine Tuning over Controlling the List of Applications that Certain apps Can see please refer to use [HMA (HideMyAppList)](https://github.com/Dr-TSNG/Hide-My-Applist) [HMA-OSS](https://github.com/frknkrc44/HMA-OSS) [Alternative] <br>
To Spoof your GPS Location please use [GPS Setter](https://github.com/jqssun/android-gps-setter)<br>
For best Android Ad Blocker [AdAway](https://adaway.org/)<br>
For great Firewall Solution stronger than as Simple Permission Based Firewall (cough cough *GOS*) use [InviZible](https://github.com/Gedsh/InviZible)<br>
For the best App Manager (Block Services, Startup and Much More) use [AppManager](https://github.com/MuntashirAkon/AppManager)<br>
To Freeze and or Disable Apps / Block use [Hail](https://github.com/aistra0528/Hail)<br>
To Block Microphone Access [PilferShush Jammer](https://github.com/kaputnikGo/PilferShushJammer)<br>
To Turn off All Sensors on the Device at Once use [Sensors Off](https://github.com/LinerSRT/SensorsOff)<br>
To Check Information on your Apps including Tracking SDK and Libraries use [LibChecker](https://github.com/LibChecker/LibChecker)<br>
Chromium based Browser [Cromite](https://github.com/uazo/cromite)<br>
Favorite Wallet (No KYC and has Swaps) [Cake Wallet](https://github.com/cake-tech/cake_wallet)<br>
For the best Secure Chatting App (Signal Fork) [Molly](https://molly.im/)<br>
PlayStore Alternative (Aurora Store)[https://github.com/whyorean/AuroraStore]
Modifying your Router Firmware use of course [OpenWRT](https://openwrt.org/)<br>


</details>


<br><br><br>


🖼️Screenshots
------------
<img width="2160" height="4800" alt="1000662232" src="https://github.com/user-attachments/assets/ac59b85f-a250-45dc-a89b-94594ea4cb15" />
<img width="2160" height="4800" alt="1000662230" src="https://github.com/user-attachments/assets/8f0f7ac5-f7f6-48ab-9c06-d174479a96da" />
<img width="2160" height="4800" alt="1000662623" src="https://github.com/user-attachments/assets/f33acba2-fa50-4743-aa40-aaa4b8e338b4" />
<img width="2160" height="4800" alt="1000662233" src="https://github.com/user-attachments/assets/d4b13014-6a5d-4469-a1c8-3b9d62ec1a71" />
<img width="2160" height="4800" alt="1000662624" src="https://github.com/user-attachments/assets/7b00dd4d-0a65-447a-8d85-86f039e9ed9b" />
<img width="2160" height="4800" alt="1000662231" src="https://github.com/user-attachments/assets/46855913-02f9-472e-8f79-7abf80ed77aa" />



💐 Donations
------------
No Donations are Accepted, Kindly Contribute to the Project Maintainance by Making Pull Requests, etc, Your Contribution is Appreciated.

🧰 Resources
------------
[Legacy FAQ HELP] <br>
*FAQ, See [here](https://github.com/SefoneQuinn/XPL-EX-Selena/blob/master/FAQ.md) for a list of often asked questions. (XPrivacy-Lua)* 

[Legacy API HELP] <br>
*API Usage, See [here](https://github.com/SefoneQuinn/XPL-EX-Selena/blob/new/APIHELP.md)*

<br>
*Telegram, [Announcement Channel] [Removed] 
<br>
*Telegram, [Discussion Group] [Removed] 
<br><br>

💳 Credits / Help
------------
[Original Dev] <br>
*Original Dev [M66B](https://github.com/M66B)*

[Pre Fork] <br>
*VDInfos Dev [VD-8](https://github.com/VD171/VD-Infos)*

[Pre Fork] <br>
*Detections research etc. [HUBERTH](https://t.me/HubertHub)*

[Post Fork] <br>
*Current Maintainer. [Sefone](https://github.com/SefoneQuinn)*
