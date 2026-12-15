package ocgcore.data;


import android.os.Parcel;
import android.os.Parcelable;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import java.util.Locale;

import ocgcore.enums.CardType;

public class Card extends CardData implements Parcelable {
    public static final int SETCODE_MAX = 4;
    public static final Creator<Card> CREATOR = new Creator<Card>() {
        @Override
        public Card createFromParcel(Parcel source) {
            return new Card(source);
        }

        @Override
        public Card[] newArray(int size) {
            return new Card[size];
        }
    };
    public String Name;
    public String Desc;
    /** 脚本提示文字 texts.str1~str16（供 MSG_SELECT_OPTION 等按卡号*16+n 解析），全空时为 null */
    public String[] Strs;

    public int RealCode;

    /** 多语言卡文本槽位数（对齐 MultiLangData 语言下标：0 中 / 1 韩 / 2 英 / 3 西 / 4 日 / 5 葡） */
    public static final int LANG_SLOTS = 6;

    /**
     * 六语言卡名/描述缓存（用户规格：卡库初始化时一次性缓存 6 种语言 cdb 全部数据在卡上）：
     * 下标对齐语言下标；主语言槽位填 Name/Desc 自身，某语言无此卡文本时该槽为 null
     * （读取时回退主语言）；数组为 null 表示尚未附加（Parcel 传输/旧数据）。
     */
    public String[] LangNames;
    public String[] LangDescs;

    /** 指定语言的卡名（无该语言文本/未附加时回退主语言 Name） */
    public String getNameForLang(int lang) {
        if (LangNames != null && lang >= 0 && lang < LangNames.length && LangNames[lang] != null) {
            return LangNames[lang];
        }
        return Name;
    }

    /** 指定语言的描述（无该语言文本/未附加时回退主语言 Desc） */
    public String getDescForLang(int lang) {
        if (LangDescs != null && lang >= 0 && lang < LangDescs.length && LangDescs[lang] != null) {
            return LangDescs[lang];
        }
        return Desc;
    }

    /** 指定语言是否有该卡文本（卡名或描述非空，不回落主语言）；主语言按 Name/Desc 判定 */
    public boolean hasLangText(int lang, int mainLang) {
        if (lang == mainLang) return !TextUtils.isEmpty(Name) || !TextUtils.isEmpty(Desc);
        String name = (LangNames != null && lang >= 0 && lang < LangNames.length) ? LangNames[lang] : null;
        String desc = (LangDescs != null && lang >= 0 && lang < LangDescs.length) ? LangDescs[lang] : null;
        return !TextUtils.isEmpty(name) || !TextUtils.isEmpty(desc);
    }

    public Card() {
    }

    public Card(Card card) {
        this((CardData) card);
        if (card != null) {
            this.Name = card.Name;
            this.Desc = card.Desc;
            this.Strs = card.Strs;
            this.RealCode = card.RealCode;
            // 多语言文本槽位与主表卡共享只读数组引用（临时/拷贝卡切语言也能取到）
            this.LangNames = card.LangNames;
            this.LangDescs = card.LangDescs;
        }
    }

    public Card(int code) {
        super(code);
        this.Name = "Unknown";
    }

    public Card(CardData cardData) {
        super();
        if (cardData != null) {
            this.Code = cardData.Code;
            this.Alias = cardData.Alias;
            this.SetCode = cardData.SetCode;
            this.Type = cardData.Type;
            this.Level = cardData.Level;
            this.Attribute = cardData.Attribute;
            this.Race = cardData.Race;
            this.Attack = cardData.Attack;
            this.Defense = cardData.Defense;
            this.LeftScale = cardData.LeftScale;
            this.RightScale = cardData.RightScale;
            this.Category = cardData.Category;
        }
    }

    protected Card(Parcel in) {
        super(in);
        this.Name = in.readString();
        this.Desc = in.readString();
        this.Strs = in.createStringArray();
        this.RealCode = in.readInt();
    }

    public static boolean isType(long Type, CardType type) {
        return ((Type & type.getId()) != 0);
    }

    public static boolean isSpellTrap(long Type) {
        return (isType(Type, CardType.Spell) || isType(Type, CardType.Trap));
    }

    public static boolean isExtraCard(long Type) {
        return (isType(Type, CardType.Fusion) || isType(Type, CardType.Synchro) || isType(Type, CardType.Xyz) || isType(Type, CardType.Link));
    }

    public static boolean isLink(long Type) {
        return isType(Type, CardType.Link);
    }

    public Card type(long type) {
        this.Type = type;
        return this;
    }

    @Override
    public int getCode() {
        if(RealCode > 0){
            return RealCode;
        }
        return Code;//super.getCode();
    }

    public void setRealCode(int realCode) {
        RealCode = realCode;
    }

    public int getStar() {
        return (Level & 0xff);
    }

    public int getLinkNumber(){
        return getStar();
    }

    public boolean isType(CardType type) {
        return ((Type & type.getId()) != 0);
    }

    public boolean onlyType(CardType type) {
        return (Type == type.getId());
    }

    public boolean isSpellTrap() {
        return isSpellTrap(Type);
    }

    public boolean isLink() {
        return isType(Type, CardType.Link);
    }

    public boolean isExtraCard() {
        return (isType(CardType.Fusion) || isType(CardType.Synchro) || isType(CardType.Xyz) || isType(Type, CardType.Link));
    }

    public long[] getSetCode() {
        long[] setcodes = new long[SETCODE_MAX];
        for (int i = 0, k = 0; i < SETCODE_MAX; k += 0x10, i++) {
            setcodes[i] = (SetCode >> k) & 0xffff;
        }
        return setcodes;
    }

    public void setSetCode(long[] setcodes) {
        int i = 0;
        this.SetCode = 0;
        if (setcodes != null) {
            for (long sc : setcodes) {
                this.SetCode += (sc << i);
                i += 0x10;
            }
        }
    }

    public boolean isSetCode(long _setcode) {
        //无字段
        if (_setcode == -1)
            return SetCode == 0;
        int settype = (int) _setcode & 0xfff;
        int setsubtype = (int) _setcode & 0xf000;
        long[] setcodes = getSetCode();
        for (long setcode : setcodes) {
            if (((int) setcode & 0xfff) == settype && ((int) setcode & 0xf000 & setsubtype) == setsubtype)
                return true;
        }
        return false;
    }

    public boolean containsName(String key){
        return Name != null && Name.toLowerCase(Locale.US).contains(key);
    }

    public boolean containsDesc(String key){
        return Desc != null && Desc.toLowerCase(Locale.US).contains(key);
    }

    /**
     * 同样一张卡，不同卡图，它们属性应该是一样的
     */
    public boolean isSame(Card c){
        if(c.Code == this.Code || c.Alias == this.Code || c.Code == this.Alias) {
            return TextUtils.equals(c.Name, this.Name) && c.Type == this.Type && c.Ot == this.Ot;
        }
        return false;
    }

    @NonNull
    @Override
    public String toString() {
        return "Card{" +
                "Code=" + Code +
                ", Alias=" + Alias +
                ", Setcode=" + SetCode +
                ", Type=" + Type +
                ", Level=" + Level +
                ", Attribute=" + Attribute +
                ", Race=" + Race +
                ", Attack=" + Attack +
                ", Defense=" + Defense +
                ", LScale=" + LeftScale +
                ", RScale=" + RightScale +
                ", Name='" + Name + '\'' +
                ", Desc='" + Desc + '\'' +
                '}';
    }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        super.writeToParcel(dest, flags);
        dest.writeString(this.Name);
        dest.writeString(this.Desc);
        dest.writeStringArray(this.Strs);
        dest.writeInt(this.RealCode);
    }
}
