# 함께 고치기

누구나 제안할 수 있습니다. 먼저 [만든 과정](docs/how-it-was-built.md)을 보면 어느 파일을 고칠지 찾기 쉽습니다.

## 문제를 알리기

**Issues** 에 앱 버전, 기기, 안드로이드 버전, 한 일, 일어난 일을 적어 주세요. 스크린샷과 기록에서 **`/mcp/…` 주소와 개인정보는 지우세요.** 그 주소를 아는 사람은 기기를 조작할 수 있습니다.

## 코드 고치기

1. 오른쪽 위 **Fork** 를 눌러 내 계정으로 복사합니다.
2. 새 브랜치에서 고칩니다.

   ```
   git clone https://github.com/<내 계정>/to-make
   cd to-make
   git switch -c fix-something
   ```
3. 아래 시험을 모두 통과시킵니다.
4. 내 저장소에 올리고 **Pull request** 를 만듭니다. 무엇이 문제였고 어떻게 확인했는지 적습니다.

## 준비물과 시험

- 서버: Node.js 22 이상
- 앱: JDK 17 이상, Android SDK 35 (`ANDROID_HOME` 설정)

```
cd relay && npm install && npm test
cd android && ./gradlew testDebugUnitTest :app:assembleDebug :playground:assembleDebug lintDebug
```

APK는 `android/app/build/outputs/apk/debug/app-debug.apk` 에 생깁니다. 다른 컴퓨터에서 만든 APK는 서명이 달라서 기존 앱을 지워야 설치됩니다.

직접 써 보려면 **자기 Cloudflare 계정에 중계 서버를 따로** 올리세요. 방법은 [README](README.md#설치)에 있습니다. 누르기나 손가락을 고쳤다면 `playground` 앱으로 기기나 에뮬레이터에서도 확인해 주세요.

## 지켜야 할 것

- 금융 앱과 결제를 막는 장치를 약하게 만들지 않습니다. `Guard.kt` 를 고치면 `CoreTest.kt` 에 시험을 추가합니다.
- 권한을 넓히는 스위치는 기본이 꺼짐이고, Claude가 켤 수 없어야 합니다.
- 볼륨 내리기로 멈추는 기능과 주황색 띠를 없애지 않습니다.
- 자동 조작을 숨기거나 안드로이드의 보안 창을 우회하는 기능은 받지 않습니다.
- 키, 토큰, 연결 주소를 커밋하지 않습니다.
