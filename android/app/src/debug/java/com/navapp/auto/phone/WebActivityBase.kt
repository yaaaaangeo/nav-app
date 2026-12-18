package com.navapp.auto.phone

import androidx.appcompat.app.AppCompatActivity

/** 디버그: 카카오 안내 화면(KNNaviView)은 AppCompatActivity 안에서만 만들 수 있어, 메인 화면을 그 위에 둔다. 릴리스는 일반 Activity. */
open class WebActivityBase : AppCompatActivity()
