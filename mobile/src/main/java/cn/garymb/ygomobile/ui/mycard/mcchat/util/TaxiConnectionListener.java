package cn.garymb.ygomobile.ui.mycard.mcchat.util;

/**
 * 连接监听类
 */

import android.text.TextUtils;
import android.util.Log;

import java.util.Timer;
import java.util.TimerTask;

import cn.garymb.ygomobile.ui.mycard.bean.McUser;
import cn.garymb.ygomobile.ui.mycard.mcchat.management.ServiceManagement;
import cn.garymb.ygomobile.ui.mycard.mcchat.management.UserManagement;
import cn.garymb.ygomobile.ui.mycard.mcchat.xmpp.McXmppClient;


public class TaxiConnectionListener {

    private final int logintime = 2000;
    private final ServiceManagement sm = ServiceManagement.getDx();

    private Timer tExit;

    public void onConnectionClosed(Exception e) {
        Log.e("TaxiConnectionListener", "连接关闭异常" + e);
        sm.setIsListener(false);

        if (e instanceof McXmppClient.StreamErrorException) {
            Log.e("TaxiConnectionListener", "Stream error - likely authentication or protocol issue", e);
            return;
        }

        synchronized (this) {
            if (tExit != null) {
                tExit.cancel();
            }
            tExit = new Timer("McChat Reconnect", true);
            tExit.schedule(new timetask(), logintime);
        }
    }

    /**
     * 取消所有待执行的重连任务，连接建立或主动断开时调用。
     */
    public void cancel() {
        synchronized (this) {
            if (tExit != null) {
                tExit.cancel();
                tExit = null;
            }
        }
    }

    private boolean reschedule(TimerTask task) {
        synchronized (this) {
            if (tExit == null) {
                return false;
            }
            try {
                tExit.schedule(task, logintime);
                return true;
            } catch (IllegalStateException e) {
                return false;
            }
        }
    }

    class timetask extends TimerTask {
        @Override
        public void run() {
            if (sm.isConnected()) {
                Log.e("TaxiConnectionListener", "已恢复连接，取消重连");
                cancel();
                return;
            }
            McUser mcUser = UserManagement.getDx().getMcUser();
            if (mcUser == null) {
                Log.w("TaxiConnectionListener", "User is null, canceling reconnect");
                return;
            }

            String username = mcUser.getUsername();
            String password = mcUser.getPassword();

            if (TextUtils.isEmpty(username) || TextUtils.isEmpty(password)) {
                Log.w("TaxiConnectionListener", "Username or password is empty, canceling reconnect");
                return;
            }

            try {
                sm.setReLogin(false);
                Log.e("TaxiConnectionListener", "尝试登录");
                if (sm.login(username, password)) {
                    sm.setReLogin(true);
                    Log.e("TaxiConnectionListener", "登录成功");
                    reschedule(new timeJoin());
                } else {
                    Log.e("TaxiConnectionListener", "重新登录");
                    reschedule(new timetask());
                }
            } catch (Exception e) {
                Log.e("TaxiConnectionListener", "Reconnect failed: " + e.getMessage(), e);
                reschedule(new timetask());
            }
        }

        class timeJoin extends TimerTask {
            @Override
            public void run() {
                try {
                    sm.setReJoin(false);
                    Log.e("TaxiConnectionListener", "尝试加入房间");
                    sm.joinChat();
                    sm.setReJoin(true);
                    Log.e("TaxiConnectionListener", "加入房间成功");
                    cancel();
                } catch (Exception e) {
                    Log.e("TaxiConnectionListener", "重新加入房间: " + e.getMessage(), e);
                    reschedule(new timeJoin());
                }
            }
        }

    }
}
