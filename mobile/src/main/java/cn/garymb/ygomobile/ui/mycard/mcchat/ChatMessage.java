package cn.garymb.ygomobile.ui.mycard.mcchat;

import cn.garymb.ygomobile.ui.mycard.mcchat.management.ServiceManagement;


public class ChatMessage {
    private String name;
    //private String time;
    private String message;
    private String avatar;

    /*
        public void setTime(String time)
        {
            this.time = time;
        }

        public String getTime()
        {
            return time;
        }
        */
    public static ChatMessage toChatMessage(String from, String body) {
        if (from == null || body == null)
            return null;
        String prefix = ServiceManagement.GROUP_ADDRESS + "/";
        if (!from.startsWith(prefix))
            return null;
        String name = from.substring(prefix.length());
        ChatMessage cm = new ChatMessage();
        cm.setName(name);
        cm.setAvatar(cm.getAvatarUrl(name));
        cm.setMessage(body);
        return cm;
    }

    public String getAvatar() {
        return avatar;
    }

    public void setAvatar(String avatar) {
        this.avatar = avatar;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
        this.avatar = getAvatarUrl(name);
    }

    public static String getAvatarUrl(String userName) {
        return "https://sapi.moecube.com:444/avatar/avatar/" + userName + "/100/ygomobile.png";
    }

}
