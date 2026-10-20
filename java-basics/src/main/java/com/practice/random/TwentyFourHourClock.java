package com.practice.random;

public class TwentyFourHourClock {

    public static void main(String[] args) {

        TwentyFourHourClock obj = new TwentyFourHourClock();
        System.out.println(obj.convertTimeTo24HourFormat("02:20 PM"));
        System.out.println(obj.convertTimeTo24HourFormat("12:20 PM"));
        System.out.println(obj.convertTimeTo24HourFormat("11:20 PM"));
        System.out.println(obj.convertTimeTo24HourFormat("11:20 AM"));


    }

    public String convertTimeTo24HourFormat(String inputTime) {
        //Sample: 02:34 PM

        String[] hhmmPart = inputTime.split(":");
        String[] amPmPart = hhmmPart[1].split(" ");

        String hourPart = hhmmPart[0];

        String amPm = amPmPart[1];

        if ("AM".equals(amPm)) {
            return hourPart + ":" + amPmPart[0];
        }
        int hourPartInt = (Integer.parseInt(hourPart) < 12 ? Integer.parseInt(hourPart) : 0) + 12;

        return (hourPartInt < 24 ? hourPartInt : "00") + ":" +amPmPart[0] ;
    }

}
